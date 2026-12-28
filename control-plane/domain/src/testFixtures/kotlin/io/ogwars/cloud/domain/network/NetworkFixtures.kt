package io.ogwars.cloud.domain.network

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.punishment.ModerationSettings
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.random.Random

fun networkSettings(
    maintenance: Boolean = false,
    motd: String = "<green>An OgCloud network",
    maintenanceMotd: String = "<red>Maintenance",
    maintenanceVersionName: String = "Maintenance",
    maxPlayers: Int = 1000,
    defaultGroupId: GroupId = GroupId("lobby"),
    tablistHeader: String = "",
    tablistFooter: String = "",
    maintenanceKickMessage: String = "<red>Maintenance",
    serverIcon: String? = null,
    eulaAcceptedAt: Instant? = null,
    timeZone: String = "Europe/Vienna",
    dateFormat: DateFormat = DateFormat.DAY_MONTH_YEAR_DOTS,
    moderation: ModerationSettings = moderationSettings(),
) = NetworkSettings(
    maintenance = maintenance,
    motd = motd,
    maintenanceMotd = maintenanceMotd,
    maintenanceVersionName = maintenanceVersionName,
    maxPlayers = maxPlayers,
    defaultGroupId = defaultGroupId,
    routingStrategy = RoutingStrategy.LEAST_FILLED,
    permissionSystemEnabled = true,
    tablistEnabled = false,
    tablistHeader = tablistHeader,
    tablistFooter = tablistFooter,
    maintenanceKickMessage = maintenanceKickMessage,
    serverIcon = serverIcon,
    eulaAcceptedAt = eulaAcceptedAt,
    requireMinecraftLink = false,
    timeZone = timeZone,
    dateFormat = dateFormat,
    moderation = moderation,
)

fun moderationSettings(
    muteMessage: String = "<red>Muted: {reason}, until {until}",
    kickMessage: String = "<red>Kicked: {reason}",
    banMessage: String = "<red>Banned: {reason}, until {until}, {left} left",
    permanentText: String = "for ever",
    mutedCommands: List<String> = listOf("r"),
    reportReasons: List<String> = listOf("Cheating", "Spam"),
) = ModerationSettings(muteMessage, kickMessage, banMessage, permanentText, mutedCommands, reportReasons)

/** A picture of random pixels, which no PNG compresses, as the settings store it. */
fun serverIcon(
    width: Int = 64,
    height: Int = 64,
    format: String = "png",
): String {
    val pixels = Random(SEED)
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    for (x in 0..<width) for (y in 0..<height) image.setRGB(x, y, pixels.nextInt())
    val file = ByteArrayOutputStream()
    check(ImageIO.write(image, format, file)) { "No writer for $format" }
    return Base64.getEncoder().encodeToString(file.toByteArray())
}

private const val SEED = 64
