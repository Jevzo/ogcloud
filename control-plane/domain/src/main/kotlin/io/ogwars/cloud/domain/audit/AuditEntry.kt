package io.ogwars.cloud.domain.audit

import java.time.Instant
import java.util.UUID

data class AuditEntry(
    val id: UUID,
    val occurredAt: Instant,
    val actor: Actor,
    val action: String,
    val targetType: String,
    val targetId: String,
    /** What the target does not say, such as the changed fields or the command that was run (D-0330). */
    val metadata: Map<String, String> = emptyMap(),
) {
    companion object {
        /** The parts of [metadata] that people write themselves; the others hold ids, numbers and OgCloud's own words. */
        fun isFreeText(key: String): Boolean = key in FREE_TEXTS || FREE_TEXT_FIELDS.any(key::startsWith)

        // A permission group's texts, and what it says about each of its permission nodes.
        private val FREE_TEXT_FIELDS = listOf("display.", "permissions.")
        private val FREE_TEXTS =
            setOf(
                "command",
                "reason",
                "kickMessage",
                "name",
                "title",
                "subtitle",
                "motd",
                "maintenanceMotd",
                // Gone since 2.0.0-alpha.15 (D-0353), but entries from before hold it for 90 days.
                "versionName",
                "maintenanceVersionName",
                "maintenanceKickMessage",
                "tablistHeader",
                "tablistFooter",
                "message",
                "muteMessage",
                "banMessage",
                "permanentText",
            )
    }
}
