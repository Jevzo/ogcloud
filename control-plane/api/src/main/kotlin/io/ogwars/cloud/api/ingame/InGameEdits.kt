package io.ogwars.cloud.api.ingame

import io.ogwars.cloud.api.audit.AuditChanges
import io.ogwars.cloud.api.audit.AuditTrail
import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.retryOnStale
import io.ogwars.cloud.messaging.actor
import org.springframework.stereotype.Component
import java.util.UUID

/** Things of a group that admins edit in game as in the dashboard: its NPCs (D-0129) and portals (D-0361). */
interface InGameEditable<T : Any> {
    /** Such as "NPC". */
    val label: String

    /** The dashboard's path for them, which the audit log names edits by. */
    val path: String

    fun find(id: UUID): Revisioned<T>?

    fun get(id: UUID): Revisioned<T> = find(id) ?: throw NoSuchElementException("$label $id does not exist")

    fun groupOf(item: T): GroupId

    /** What the audit log compares before and after an edit. */
    fun audited(item: T): Any

    /** The fields of [audited] of which the log only says that they changed. */
    val unshown: Set<String> get() = emptySet()

    /** Saves [item] under its own id, so a redelivered in-game create cannot add a second one. */
    fun create(
        actor: Actor,
        item: T,
    ): Revisioned<T>

    /** Only against the version the caller read, so nobody's edit undoes another's unseen (D-0331). */
    fun update(
        actor: Actor,
        expectedVersion: Long,
        item: T,
    ): Revisioned<T>

    fun delete(
        actor: Actor,
        id: UUID,
    )
}

/**
 * Applies in-game edits like the dashboard's, with the player as the audited actor. The gateway checked the admin; an
 * edit only touches what belongs to the group it came from.
 */
@Component
class InGameEdits(
    private val trail: AuditTrail,
    private val changes: AuditChanges,
) {
    fun <T : Any> create(
        items: InGameEditable<T>,
        event: EventMetadata,
        group: GroupId,
        id: UUID,
        item: T,
    ) {
        items.requireIn(group, id, item)
        items.create(event.actor(), item)
        record(items, event, "POST ${items.path}", id)
    }

    /** Applies [patch] to what is stored now, so it changes only what it names (D-0140). */
    fun <T : Any> update(
        items: InGameEditable<T>,
        event: EventMetadata,
        group: GroupId,
        id: UUID,
        patch: (T) -> T,
    ) {
        val details =
            retryOnStale(ATTEMPTS) {
                val stored = items.get(id)
                items.requireIn(group, id, stored.value)
                val updated = items.update(event.actor(), stored.revision, patch(stored.value))
                changes.between(items.audited(stored.value), items.audited(updated.value), items.unshown)
            } ?: throw ConflictException("${items.label} $id kept changing; try again")
        record(items, event, "PUT ${items.path}/{id}", id, details)
    }

    /** Something already gone stays gone: a redelivered delete changes nothing. */
    fun <T : Any> delete(
        items: InGameEditable<T>,
        event: EventMetadata,
        group: GroupId,
        id: UUID,
    ) {
        val stored = items.find(id)?.value ?: return
        items.requireIn(group, id, stored)
        items.delete(event.actor(), id)
        record(items, event, "DELETE ${items.path}/{id}", id)
    }

    private fun <T : Any> InGameEditable<T>.requireIn(
        group: GroupId,
        id: UUID,
        item: T,
    ) = require(groupOf(item) == group) { "$label $id belongs to ${groupOf(item)}, not $group" }

    private fun record(
        items: InGameEditable<*>,
        event: EventMetadata,
        action: String,
        id: UUID,
        details: Map<String, String> = emptyMap(),
    ) = trail.record(event, action, items.path.substringAfterLast('/'), id.toString(), details)

    private companion object {
        const val ATTEMPTS = 3
    }
}
