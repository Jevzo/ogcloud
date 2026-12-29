package io.ogwars.cloud.controller.punishment

import io.ogwars.cloud.controller.lifecycle.update
import io.ogwars.cloud.domain.punishment.Lift
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.Revisioned
import java.time.Instant
import java.util.UUID

/** Raises the version of [players] with every change, as the real one does. */
class InMemoryPunishmentStore(
    private val players: PlayerStore,
) : PunishmentStore {
    private val punishments = mutableMapOf<UUID, Punishment>()

    override fun add(
        id: UUID,
        playerUuid: UUID,
        by: Moderator,
        at: Instant,
        templateId: UUID?,
        caseId: UUID?,
        sentence: (earlier: List<Punishment>) -> Sentence,
    ): Punishment {
        val player = players.find(playerUuid) ?: throw NoSuchElementException()
        val ordered = sentence(punishments.values.filter { it.template?.templateId == templateId })
        return save(
            Punishment(
                id,
                punishments.size + 1L,
                playerUuid,
                player.name,
                ordered.kind,
                ordered.reason,
                message = null,
                ordered.template,
                at,
                by,
                ordered.duration?.let(at::plus),
                lift = null,
                caseId,
            ),
        )
    }

    private fun save(punishment: Punishment): Punishment {
        punishments[punishment.id] = punishment
        players.find(punishment.playerUuid)?.let { players.updateRank(it.rank) }
        return punishment
    }

    override fun find(id: UUID) = punishments[id]

    override fun running(
        playerUuid: UUID,
        now: Instant,
    ) = punishments.values
        .filter { it.playerUuid == playerUuid && it.isRunning(now) }
        .map { it.copy(playerName = players.find(playerUuid)?.name) }

    override fun lift(
        playerUuid: UUID,
        kind: PunishmentKind,
        by: Moderator,
        at: Instant,
    ) = running(playerUuid, at).filter { it.kind == kind }.onEach { save(it.copy(lift = Lift(at, by))) }.size

    override fun shorten(
        id: UUID,
        endsAt: Instant,
        now: Instant,
    ) = save(punishments.getValue(id).copy(endsAt = endsAt))

    override fun list(
        filter: PunishmentFilter,
        now: Instant,
        before: UUID?,
        limit: Int,
    ) = punishments.values
        .filter { filter.playerUuid == null || it.playerUuid == filter.playerUuid }
        .sortedByDescending { it.number }
        .take(limit)

    override fun erase(
        playerUuid: UUID,
        now: Instant,
    ) = punishments.values.count { it.playerUuid == playerUuid }
}

class InMemoryPunishmentTemplateStore : PunishmentTemplateStore {
    private val templates = mutableMapOf<UUID, Revisioned<PunishmentTemplate>>()

    override fun findAll() = templates.values.sortedBy { it.value.name }

    override fun find(id: UUID) = templates[id]

    override fun findByName(name: String) = findAll().find { it.value.name.equals(name, ignoreCase = true) }

    override fun create(template: PunishmentTemplate) {
        templates[template.id] = Revisioned(template, 0)
    }

    override fun update(
        expectedVersion: Long,
        template: PunishmentTemplate,
    ) = templates.update(template.id, expectedVersion, template)

    override fun delete(id: UUID) {
        templates.remove(id)
    }
}
