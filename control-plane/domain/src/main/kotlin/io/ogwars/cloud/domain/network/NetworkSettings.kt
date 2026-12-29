package io.ogwars.cloud.domain.network

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.punishment.ModerationSettings
import io.ogwars.cloud.domain.text.FieldText
import io.ogwars.cloud.domain.text.requireTexts
import io.ogwars.cloud.text.TextField
import java.time.Instant
import java.time.ZoneId

enum class RoutingStrategy {
    LEAST_FILLED,
    MOST_FILLED,
    BALANCED,
    ROUND_ROBIN,
}

/** How dates look that players read. */
enum class DateFormat(
    /** For java.time's DateTimeFormatter. */
    val pattern: String,
) {
    /** 2027-01-31 18:00 */
    YEAR_MONTH_DAY("yyyy-MM-dd HH:mm"),

    /** 31.01.2027 18:00 */
    DAY_MONTH_YEAR_DOTS("dd.MM.yyyy HH:mm"),

    /** 31/01/2027 18:00 */
    DAY_MONTH_YEAR_SLASHES("dd/MM/yyyy HH:mm"),

    /** 01/31/2027 6:00 PM */
    MONTH_DAY_YEAR("MM/dd/yyyy h:mm a"),
}

/** Network-wide settings; texts are in OgCloud's tag format (D-0200). */
data class NetworkSettings(
    val maintenance: Boolean,
    val motd: String,
    val maintenanceMotd: String,
    val maintenanceVersionName: String,
    val maxPlayers: Int,
    val defaultGroupId: GroupId,
    val routingStrategy: RoutingStrategy,
    val permissionSystemEnabled: Boolean,
    val tablistEnabled: Boolean,
    val tablistHeader: String,
    val tablistFooter: String,
    val maintenanceKickMessage: String,
    /** The server list's icon, a 64 × 64 PNG in base64 (D-0291); null shows Minecraft's own. */
    val serverIcon: String?,
    /** Servers do not start before a network owner accepts the Minecraft EULA (D-0046). */
    val eulaAcceptedAt: Instant?,
    val requireMinecraftLink: Boolean,
    /** The zone of dates that players read, by its IANA name. */
    val timeZone: String,
    val dateFormat: DateFormat,
    val moderation: ModerationSettings,
) {
    init {
        require(maxPlayers > 0) { "maxPlayers must be positive" }
    }

    val eulaAccepted: Boolean get() = eulaAcceptedAt != null

    /** Refuses texts their fields may not hold, a picture that is no server icon and an unknown time zone, before a save. */
    fun requireValid() {
        requireTexts(
            FieldText("motd", TextField.MOTD, motd),
            FieldText("maintenanceMotd", TextField.MAINTENANCE_MOTD, maintenanceMotd),
            FieldText("maintenanceVersionName", TextField.MAINTENANCE_VERSION_NAME, maintenanceVersionName),
            FieldText("tablistHeader", TextField.TABLIST_HEADER, tablistHeader),
            FieldText("tablistFooter", TextField.TABLIST_FOOTER, tablistFooter),
            FieldText("maintenanceKickMessage", TextField.MAINTENANCE_KICK_MESSAGE, maintenanceKickMessage),
        )
        serverIcon?.let(::requireServerIcon)
        require(timeZone in ZoneId.getAvailableZoneIds()) { "Unknown time zone '$timeZone'; write e.g. Europe/Vienna" }
        moderation.requireValid()
    }
}
