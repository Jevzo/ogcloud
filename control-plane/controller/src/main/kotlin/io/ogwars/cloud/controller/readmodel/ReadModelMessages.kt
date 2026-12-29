package io.ogwars.cloud.controller.readmodel

import io.ogwars.cloud.contracts.events.v1.GroupUpdated
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.PunishmentSettings
import io.ogwars.cloud.contracts.events.v1.ServerListTexts
import io.ogwars.cloud.contracts.node.v1.GroupInfo
import io.ogwars.cloud.contracts.node.v1.ListChatRulesResponse
import io.ogwars.cloud.contracts.node.v1.ListGroupsResponse
import io.ogwars.cloud.contracts.node.v1.ListNpcsResponse
import io.ogwars.cloud.contracts.node.v1.ListPermissionGroupsResponse
import io.ogwars.cloud.contracts.node.v1.ListPortalsResponse
import io.ogwars.cloud.contracts.node.v1.ListPunishmentTemplatesResponse
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.network.NetworkSettings
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.player.Player
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.punishment.inForce
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.livestate.toProto
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.TextError
import io.ogwars.cloud.text.toJson
import io.ogwars.cloud.text.toLegacy
import java.time.Instant
import io.ogwars.cloud.domain.permission.PermissionGroup as DomainPermissionGroup

/**
 * The node-facing messages read models store (D-0077). Versions are the database row versions; a node applies an
 * update only when it is newer than its cached entry and drops the entry on a delete.
 */
object ReadModelMessages {
    /** A stored text shown as written, since it is not valid: its label, its source and why (D-0205). */
    fun interface InvalidText {
        fun report(
            label: String,
            source: String,
            errors: List<TextError>,
        )
    }

    fun networkSettings(
        settings: Revisioned<NetworkSettings>,
        rulePunishes: Boolean,
        invalid: InvalidText,
    ): NetworkSettingsUpdated {
        val s = settings.value
        return NetworkSettingsUpdated
            .newBuilder()
            .setVersion(settings.revision)
            .setMaintenance(s.maintenance)
            .setMotd(s.motd)
            .setMaxPlayers(s.maxPlayers)
            .setDefaultGroupId(s.defaultGroupId.value)
            .setRoutingStrategy(s.routingStrategy.toProto())
            .setPermissionSystemEnabled(s.permissionSystemEnabled)
            .setTablistEnabled(s.tablistEnabled)
            .setTablistHeader(s.tablistHeader)
            .setTablistFooter(s.tablistFooter)
            .setMaintenanceKickMessage(s.maintenanceKickMessage)
            .setServerList(serverList(s, invalid))
            .setPunishments(punishmentSettings(s))
            .addAllReportReasons(s.moderation.reportReasons)
            .setKeepsChat(rulePunishes || s.moderation.reportReasons.isNotEmpty())
            .build()
    }

    private fun punishmentSettings(s: NetworkSettings): PunishmentSettings =
        PunishmentSettings
            .newBuilder()
            .setMuteMessage(s.moderation.muteMessage)
            .setKickMessage(s.moderation.kickMessage)
            .setBanMessage(s.moderation.banMessage)
            .setPermanentText(s.moderation.permanentText)
            .setTimeZone(s.timeZone)
            .setDatePattern(s.dateFormat.pattern)
            .addAllMutedCommands(s.moderation.mutedCommands)
            .build()

    /** The status ping's texts, rendered here so the load balancer parses no tags (D-0202, D-0204). */
    private fun serverList(
        s: NetworkSettings,
        invalid: InvalidText,
    ): ServerListTexts {
        fun stored(
            label: String,
            source: String,
        ) = RichText.stored(source) { invalid.report(label, source, it) }
        val motd = stored("motd", s.motd)
        val maintenanceMotd = stored("maintenanceMotd", s.maintenanceMotd)
        return ServerListTexts
            .newBuilder()
            .setMotdJson(motd.toJson())
            .setMotdLegacy(motd.toLegacy())
            .setMaintenanceMotdJson(maintenanceMotd.toJson())
            .setMaintenanceMotdLegacy(maintenanceMotd.toLegacy())
            .setMaintenanceVersionNameLegacy(stored("maintenanceVersionName", s.maintenanceVersionName).toLegacy())
            .build()
    }

    fun group(group: Revisioned<Group>): GroupUpdated =
        GroupUpdated
            .newBuilder()
            .setVersion(group.revision)
            .setGroupId(group.value.id.value)
            .setGroupType(group.value.type.toProto())
            .setMaintenance(group.value.maintenance)
            .build()

    fun groupList(groups: List<Group>): ListGroupsResponse =
        ListGroupsResponse
            .newBuilder()
            .addAllGroups(
                groups.sortedBy { it.id.value }.map {
                    GroupInfo
                        .newBuilder()
                        .setGroupId(it.id.value)
                        .setGroupType(it.type.toProto())
                        .setMaintenance(it.maintenance)
                        .setProfileId(it.profileId)
                        .setMinOnline(it.scaling.minOnline)
                        .setMaxInstances(it.scaling.maxInstances)
                        .setPlayersPerServer(it.scaling.playersPerServer)
                        .build()
                },
            ).build()

    fun permissionGroup(group: Revisioned<DomainPermissionGroup>): PermissionGroup {
        val g = group.value
        return PermissionGroup
            .newBuilder()
            .setPermissionGroupId(g.id)
            .setName(g.name)
            .setWeight(g.weight)
            .addAllPermissions(g.permissions.keys.sorted())
            .setChatPrefix(g.display.chatPrefix)
            .setChatSuffix(g.display.chatSuffix)
            .setNameFormat(g.display.nameFormat)
            .setTabPrefix(g.display.tabPrefix)
            .setVersion(group.revision)
            .setIsDefault(g.isDefault)
            .build()
    }

    fun permissionGroupList(groups: List<Revisioned<DomainPermissionGroup>>): ListPermissionGroupsResponse =
        ListPermissionGroupsResponse
            .newBuilder()
            .addAllPermissionGroups(groups.sortedBy { it.value.id }.map(::permissionGroup))
            .build()

    /** [punishments] must have been read after the player, or a node may keep a copy without the newest one. */
    fun playerProfile(
        player: Player,
        punishments: List<Punishment>,
        now: Instant,
    ): PlayerProfile =
        PlayerProfile
            .newBuilder()
            .setPlayerUuid(player.uuid.toString())
            .setPlayerName(player.name)
            .setPermissionGroupId(player.rank.groupId)
            .setVersion(player.rankVersion)
            .setReportNoticesOff(!player.reportNotices)
            .setHidden(player.hidden)
            .apply {
                player.rank.expiresAt?.let { setRankExpiresAt(it.toTimestamp()) }
                punishments.inForce(PunishmentKind.MUTE, now)?.let { setMute(it.toProto()) }
                punishments.inForce(PunishmentKind.BAN, now)?.let { setBan(it.toProto()) }
            }.build()

    fun punishmentTemplates(templates: List<PunishmentTemplate>): ListPunishmentTemplatesResponse =
        ListPunishmentTemplatesResponse
            .newBuilder()
            .addAllTemplates(templates.map(PunishmentTemplate::toProto))
            .build()

    fun npcs(npcs: List<Npc>): ListNpcsResponse =
        ListNpcsResponse.newBuilder().addAllNpcs(npcs.map(Npc::toProto)).build()

    fun portals(portals: List<Portal>): ListPortalsResponse =
        ListPortalsResponse.newBuilder().addAllPortals(portals.map(Portal::toProto)).build()

    fun chatRules(rules: List<ChatRule>): ListChatRulesResponse =
        ListChatRulesResponse.newBuilder().addAllRules(rules.map(ChatRule::toProto)).build()
}
