package io.ogwars.cloud.domain.permission

import io.ogwars.cloud.domain.text.FieldText
import io.ogwars.cloud.domain.text.requireTexts
import io.ogwars.cloud.text.GrantedNodes
import io.ogwars.cloud.text.TextField
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * How a rank appears in chat and the tablist, in the tag format (D-0200). The name format shows `{name}`; empty, the
 * catalog's default applies (D-0203).
 */
data class RankDisplay(
    val chatPrefix: String = "",
    val chatSuffix: String = "",
    val nameFormat: String = "",
    val tabPrefix: String = "",
) {
    /** Refuses texts their fields may not hold, before the group is saved (D-0205). */
    fun requireValidTexts() =
        requireTexts(
            FieldText("chatPrefix", TextField.CHAT_PREFIX, chatPrefix),
            FieldText("chatSuffix", TextField.CHAT_SUFFIX, chatSuffix),
            FieldText("nameFormat", TextField.NAME_FORMAT, nameFormat),
            FieldText("tabPrefix", TextField.TAB_PREFIX, tabPrefix),
        )
}

data class PermissionGroup(
    val id: String,
    val name: String,
    /** Higher weights sort first in the tablist. */
    val weight: Int,
    /** Permission node to its human-readable description. */
    val permissions: Map<String, String>,
    val display: RankDisplay,
    val isDefault: Boolean,
) {
    init {
        require(
            ID.matches(id),
        ) { "Permission group id must be lowercase letters, digits, '_' or '-', starting with a letter" }
        require(name.isNotBlank()) { "Permission group name must not be blank" }
        require(permissions.keys.none(String::isBlank)) { "Permission nodes must not be blank" }
    }

    fun grants(permission: String): Boolean = GrantedNodes(permissions.keys).grants(permission)

    /** Refuses nodes and texts that would do nothing or show wrong, before the group is saved. */
    fun requireValid() {
        permissions.keys.forEach(GrantedNodes::require)
        display.requireValidTexts()
    }

    companion object {
        /** The id rule, also published in the API contract for the apps' forms. */
        const val ID_PATTERN = "^[a-z][a-z0-9_-]{0,31}$"
        private val ID = Regex(ID_PATTERN)
    }
}

/** A player's rank; [expiresAt] is null for permanent ranks. */
data class PlayerRank(
    val playerUuid: UUID,
    val groupId: String,
    val expiresAt: Instant?,
) {
    fun isExpired(now: Instant): Boolean = expiresAt != null && !now.isBefore(expiresAt)

    companion object {
        /** A null [duration] makes the rank permanent. */
        fun assign(
            playerUuid: UUID,
            groupId: String,
            duration: Duration?,
            now: Instant,
        ): PlayerRank {
            require(duration == null || duration.isPositive) { "A timed rank must last longer than zero" }
            val expiresAt =
                duration?.let {
                    runCatching { now.plus(it) }.getOrElse { e ->
                        throw IllegalArgumentException("Rank duration ends beyond the supported date range", e)
                    }
                }
            return PlayerRank(playerUuid = playerUuid, groupId = groupId, expiresAt = expiresAt)
        }
    }
}
