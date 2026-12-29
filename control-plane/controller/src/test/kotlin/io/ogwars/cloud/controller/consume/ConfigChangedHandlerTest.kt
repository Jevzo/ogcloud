package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.ConfigChanged
import io.ogwars.cloud.contracts.events.v1.EntityChanged
import io.ogwars.cloud.contracts.events.v1.GroupUpdated
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.NodeBroadcast.UpdateCase
import io.ogwars.cloud.contracts.events.v1.PlayerRankChanged
import io.ogwars.cloud.contracts.node.v1.ListChatRulesResponse
import io.ogwars.cloud.contracts.node.v1.ListGroupsResponse
import io.ogwars.cloud.contracts.node.v1.ListNpcsResponse
import io.ogwars.cloud.contracts.node.v1.ListPermissionGroupsResponse
import io.ogwars.cloud.contracts.node.v1.ListPortalsResponse
import io.ogwars.cloud.contracts.node.v1.ListPunishmentTemplatesResponse
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.punishment.InMemoryPunishmentStore
import io.ogwars.cloud.controller.punishment.InMemoryPunishmentTemplateStore
import io.ogwars.cloud.controller.readmodel.InMemoryChatRuleStore
import io.ogwars.cloud.controller.readmodel.InMemoryNpcStore
import io.ogwars.cloud.controller.readmodel.InMemoryPermissionGroupStore
import io.ogwars.cloud.controller.readmodel.InMemoryPlayerStore
import io.ogwars.cloud.controller.readmodel.InMemoryPortalStore
import io.ogwars.cloud.controller.readmodel.PlayerPermissions
import io.ogwars.cloud.controller.readmodel.ReadModelMessages
import io.ogwars.cloud.controller.readmodel.ReadModelSync
import io.ogwars.cloud.controller.readmodel.RecordingBroadcasts
import io.ogwars.cloud.controller.readmodel.permissionGroup
import io.ogwars.cloud.controller.template.InMemoryTemplateVersionStore
import io.ogwars.cloud.controller.template.TemplateVersions
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.moderation.ChatCheck
import io.ogwars.cloud.domain.moderation.RulePunishment
import io.ogwars.cloud.domain.moderation.chatRule
import io.ogwars.cloud.domain.network.moderationSettings
import io.ogwars.cloud.domain.network.networkSettings
import io.ogwars.cloud.domain.network.serverIcon
import io.ogwars.cloud.domain.npc.Location
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.portal.Portal
import io.ogwars.cloud.domain.portal.PortalPlace
import io.ogwars.cloud.domain.portal.PortalTarget
import io.ogwars.cloud.domain.punishment.MODERATOR
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.punishment.punishmentTemplate
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.InMemoryObjectStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.livestate.ValkeyKeys
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.ogwars.cloud.livestate.ValkeySessionStore
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.ogwars.cloud.text.PortalKind
import io.ogwars.cloud.text.PortalShape
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class ConfigChangedHandlerTest {
    private val f = LifecycleFixture(listOf(group(id = "lobby"), group(id = "bedwars")))
    private val readModels = ValkeyReadModelStore(TestValkey.connection)
    private val sessions = ValkeySessionStore(TestValkey.connection)
    private val permissionGroups =
        InMemoryPermissionGroupStore(
            permissionGroup("default", isDefault = true),
            permissionGroup(
                "vip",
                permissions =
                    mapOf("b.node" to "", "a.node" to ""),
            ),
        )
    private val npcs = InMemoryNpcStore()
    private val portals = InMemoryPortalStore()
    private val players = InMemoryPlayerStore()
    private val broadcasts = RecordingBroadcasts()
    private val templates =
        TemplateVersions(
            f.servers,
            f.groupStore,
            InMemoryTemplateVersionStore(),
            readModels,
            f.unsaved,
            InMemoryObjectStore(),
            f.pods,
            { UUID.randomUUID() },
            f.clock,
        )
    private val punishments = InMemoryPunishmentStore(players)
    private val punishmentTemplates = InMemoryPunishmentTemplateStore()
    private val chatRules = InMemoryChatRuleStore()
    private val permissions =
        PlayerPermissions(players, permissionGroups, punishments, sessions, readModels, broadcasts, f.clock)
    private val sync = syncOf(f.groupStore)
    private val handler = ConfigChangedHandler(sync, permissions)

    @Test
    fun `a group change refreshes its read model, a deletion removes it`() {
        handler.handle(change("bedwars") { setGroup(entity("bedwars")) })

        GroupUpdated.parseFrom(readModels.get(ReadModelKind.GROUP, "bedwars")).groupId shouldBe "bedwars"
        groupList() shouldContainExactly listOf("bedwars", "lobby")
        f.removeGroup(GroupId("bedwars"))
        handler.handle(change("bedwars") { setGroup(entity("bedwars", deleted = true)) })

        readModels.get(ReadModelKind.GROUP, "bedwars") shouldBe null
        groupList() shouldContainExactly listOf("lobby")
        broadcasts.sent.map { it.group.deleted } shouldContainExactly listOf(false, true)
    }

    @Test
    fun `re-enabling the permission system re-sends every online player's rank`() {
        val online = UUID.randomUUID()
        players.recordSeen(online, "Steve", f.clock.instant(), PlayerRank(online, "vip", null))
        players.updateRank(PlayerRank(online, "vip", null))
        sessions.put(PlayerSession(online, "Steve", UUID.randomUUID(), null, "vip", 0, f.clock.instant()))
        val settings = f.network.load()
        f.network.save(settings.revision, settings.value.copy(permissionSystemEnabled = false))
        handler.handle(change("network") { setNetworkSettings(entity("network")) })
        broadcasts.sent.clear()

        val disabled = f.network.load()
        f.network.save(disabled.revision, disabled.value.copy(permissionSystemEnabled = true))
        handler.handle(change("network") { setNetworkSettings(entity("network")) })

        NetworkSettingsUpdated
            .parseFrom(
                readModels.get(ReadModelKind.NETWORK_SETTINGS, ValkeyKeys.NETWORK_SETTINGS_ID),
            ).permissionSystemEnabled shouldBe
            true
        broadcasts.sent.map { it.updateCase } shouldContainExactly
            listOf(UpdateCase.NETWORK_SETTINGS, UpdateCase.PLAYER_PERMISSIONS)
        sessions.get(online)?.value?.rankVersion shouldBe 1
    }

    @Test
    fun `the server icon has a read model of its own, which nodes are not sent`() {
        val icon = serverIcon()
        saveIcon(icon)
        handler.handle(change("network") { setNetworkSettings(entity("network")) })

        storedIcon() shouldBe icon
        broadcasts.sent.single().serializedSize shouldBeLessThan icon.length

        saveIcon(null)
        handler.handle(change("network") { setNetworkSettings(entity("network")) })
        storedIcon() shouldBe null
    }

    @Test
    fun `a resync brings back a lost server icon and drops a removed one`() {
        val icon = serverIcon()
        saveIcon(icon)
        sync.resyncAll()
        storedIcon() shouldBe icon

        saveIcon(null)
        sync.resyncAll()
        storedIcon() shouldBe null
    }

    private fun saveIcon(icon: String?) {
        val settings = f.network.load()
        f.network.save(settings.revision, settings.value.copy(serverIcon = icon))
    }

    private fun storedIcon() =
        readModels.get(ReadModelKind.SERVER_ICON, ValkeyKeys.NETWORK_SETTINGS_ID)?.decodeToString()

    @Test
    fun `permission groups list their nodes in a stable order`() {
        handler.handle(change("vip") { setPermissionGroup(entity("vip")) })

        PermissionGroup
            .parseFrom(
                readModels.get(ReadModelKind.PERMISSION_GROUP, "vip"),
            ).permissionsList shouldContainExactly
            listOf("a.node", "b.node")
        permissionGroupList() shouldContainExactly listOf("default" to true, "vip" to false)
        permissionGroups.delete("vip")
        handler.handle(change("vip") { setPermissionGroup(entity("vip", deleted = true)) })
        readModels.get(ReadModelKind.PERMISSION_GROUP, "vip") shouldBe null
        permissionGroupList() shouldContainExactly listOf("default" to true)
    }

    private fun permissionGroupList() =
        ListPermissionGroupsResponse
            .parseFrom(readModels.get(ReadModelKind.PERMISSION_GROUP_LIST, ValkeyKeys.LIST_ID))
            .permissionGroupsList
            .map { it.permissionGroupId to it.isDefault }

    @Test
    fun `a rank change reaches online players only through their session`() {
        val online = UUID.randomUUID()
        val offline = UUID.randomUUID()
        listOf(online, offline).forEach {
            players.recordSeen(it, "p$it".take(16), f.clock.instant(), PlayerRank(it, "default", null))
        }
        sessions.put(PlayerSession(online, "Steve", UUID.randomUUID(), null, "default", 0, f.clock.instant()))
        listOf(online, offline).forEach { players.updateRank(PlayerRank(it, "vip", null)) }

        listOf(
            online,
            offline,
        ).forEach { player -> handler.handle(change(player.toString()) { setPlayerRank(rank(player)) }) }

        PlayerProfile
            .parseFrom(
                readModels.get(ReadModelKind.PLAYER_PROFILE, offline.toString()),
            ).permissionGroupId shouldBe
            "vip"
        sessions.get(online)?.value?.permissionGroupId shouldBe "vip"
        broadcasts.sent.map { it.playerPermissions.playerUuid } shouldContainExactly listOf(online.toString())
    }

    @Test
    fun `an NPC change rebuilds its group's NPC list`() {
        val npc = Npc(UUID.randomUUID(), GroupId("lobby"), Location("world", 1.0, 64.0, 2.0), title = "Bedwars")
        npcs.create(npc)

        handler.handle(change("lobby") { setNpc(entity(npc.id.toString())) })

        ListNpcsResponse.parseFrom(readModels.get(ReadModelKind.NPCS_BY_GROUP, "lobby")).npcsList.map {
            it.title
        } shouldContainExactly
            listOf("Bedwars")
    }

    @Test
    fun `a portal change rebuilds its group's list and tells its servers`() {
        val gate = portal("lobby")
        portals.create(gate)

        handler.handle(change("lobby") { setPortal(entity(gate.id.toString())) })

        ListPortalsResponse
            .parseFrom(readModels.get(ReadModelKind.PORTALS_BY_GROUP, "lobby"))
            .portalsList
            .map { it.name } shouldContainExactly listOf("gate")
        broadcasts.sent
            .single()
            .portals.groupId shouldBe "lobby"
    }

    @Test
    fun `a mute reaches the proxy and the profile of an online player`() {
        val online = UUID.randomUUID()
        players.recordSeen(online, "Alex", f.clock.instant(), PlayerRank(online, "default", null))
        sessions.put(PlayerSession(online, "Alex", UUID.randomUUID(), null, "default", 0, f.clock.instant()))
        punishments.add(UUID.randomUUID(), online, MODERATOR, f.clock.instant(), null) {
            Sentence(PunishmentKind.MUTE, "Spam", null)
        }

        handler.handle(change(online.toString()) { setPlayerRank(rank(online)) })

        PlayerProfile
            .parseFrom(readModels.get(ReadModelKind.PLAYER_PROFILE, online.toString()))
            .mute.reason shouldBe "Spam"
        broadcasts.sent.map { it.playerPermissions.playerUuid } shouldContainExactly listOf(online.toString())
    }

    @Test
    fun `punishment templates are listed for the gateway, after a change and a resync`() {
        val template = punishmentTemplate()
        punishmentTemplates.create(template)

        handler.handle(change(template.id.toString()) { setPunishmentTemplate(entity(template.id.toString())) })
        templateNames() shouldContainExactly listOf("Chat spam")
        punishmentTemplates.delete(template.id)
        sync.resyncAll()

        templateNames() shouldBe emptyList()
    }

    private fun templateNames() =
        ListPunishmentTemplatesResponse
            .parseFrom(readModels.get(ReadModelKind.PUNISHMENT_TEMPLATE_LIST, ValkeyKeys.LIST_ID))
            .templatesList
            .map { it.name }

    @Test
    fun `servers get the chat rules that are on, and proxies keep the chat while one of them punishes`() {
        val off = chatRule("Links", ChatCheck.Links(emptyList()), enabled = false)
        val rule = chatRule()
        chatRules.create(off)
        chatRules.create(rule)
        f.network.save(0, networkSettings(moderation = moderationSettings(reportReasons = emptyList())))
        sync.resyncAll()
        broadcasts.sent.clear()

        handler.handle(change("network") { setChatRule(entity(rule.id.toString())) })

        listedRules().map { it.ruleId } shouldContainExactly listOf(rule.id.toString())
        listedRules().single().words.wordsList shouldContainExactly listOf("idiot")
        broadcasts.sent.map { it.updateCase } shouldContainExactly listOf(UpdateCase.CHAT_RULES)
        keepsChat() shouldBe false

        chatRules.update(0, rule.copy(punishment = RulePunishment(UUID.randomUUID(), 3, Duration.ofMinutes(5))))
        handler.handle(change("network") { setChatRule(entity(rule.id.toString())) })

        listedRules().single().punishes shouldBe true
        broadcasts.sent.drop(1).map { it.updateCase } shouldContainExactly
            listOf(UpdateCase.CHAT_RULES, UpdateCase.NETWORK_SETTINGS)
        keepsChat() shouldBe true
        sync.resyncAll()
        broadcasts.sent.size shouldBe 3
    }

    private fun listedRules() =
        ListChatRulesResponse
            .parseFrom(readModels.get(ReadModelKind.CHAT_RULE_LIST, ValkeyKeys.LIST_ID))
            .rulesList

    private fun keepsChat() =
        NetworkSettingsUpdated
            .parseFrom(readModels.get(ReadModelKind.NETWORK_SETTINGS, ValkeyKeys.NETWORK_SETTINGS_ID))
            .keepsChat

    @Test
    fun `a change only another release knows is left alone`() {
        handler.handle(change("network") {})
    }

    private fun syncOf(groups: GroupStore) =
        ReadModelSync(
            groups,
            f.network,
            permissionGroups,
            npcs,
            portals,
            punishmentTemplates,
            chatRules,
            readModels,
            broadcasts,
            permissions,
            sessions,
            templates,
        )

    private fun groupList() =
        ListGroupsResponse
            .parseFrom(readModels.get(ReadModelKind.GROUP_LIST, ValkeyKeys.LIST_ID))
            .groupsList
            .map { it.groupId }

    private fun change(
        subject: String,
        body: ConfigChanged.Builder.() -> Unit,
    ): ConfigChanged =
        ConfigChanged
            .newBuilder()
            .setSubjectId(subject)
            .apply(body)
            .build()

    private fun entity(
        id: String,
        deleted: Boolean = false,
    ) = EntityChanged
        .newBuilder()
        .setId(id)
        .setDeleted(deleted)
        .build()

    private fun rank(player: UUID) =
        PlayerRankChanged
            .newBuilder()
            .setPlayerUuid(player.toString())
            .build()

    @Test
    fun `a resync repairs stale read models and broadcasts only what differs`() {
        sync.resyncAll()
        broadcasts.sent.clear()

        sync.resyncAll()
        broadcasts.sent shouldBe emptyList()

        readModels.delete(ReadModelKind.GROUP, "lobby")
        readModels.delete(ReadModelKind.GROUP_LIST, ValkeyKeys.LIST_ID)
        readModels.put(ReadModelKind.GROUP, "gone", byteArrayOf(1))
        readModels.put(ReadModelKind.PERMISSION_GROUP, "gone", byteArrayOf(1))
        sync.resyncAll()

        groupList() shouldContainExactly listOf("bedwars", "lobby")

        val lobby = f.groupStore.find(GroupId("lobby")).shouldNotBeNull()
        readModels.get(ReadModelKind.GROUP, "lobby") shouldBe ReadModelMessages.group(lobby).toByteArray()
        readModels.get(ReadModelKind.GROUP, "gone") shouldBe null
        readModels.get(ReadModelKind.PERMISSION_GROUP, "gone") shouldBe null
        broadcasts.sent.map { it.updateCase to it.subjectId } shouldContainExactly
            listOf(UpdateCase.GROUP to "lobby", UpdateCase.GROUP to "gone", UpdateCase.PERMISSION_GROUP to "gone")
    }

    @Test
    fun `a resync repairs the rank of an online player whose announcement was lost`() {
        val online = UUID.randomUUID()
        players.recordSeen(online, "Alex", f.clock.instant(), PlayerRank(online, "default", null))
        sessions.put(PlayerSession(online, "Alex", UUID.randomUUID(), null, "default", 0, f.clock.instant()))
        players.updateRank(PlayerRank(online, "vip", null))

        sync.resyncAll()

        sessions.get(online)?.value?.permissionGroupId shouldBe "vip"
        PlayerProfile
            .parseFrom(
                readModels.get(ReadModelKind.PLAYER_PROFILE, online.toString()),
            ).permissionGroupId shouldBe
            "vip"
        broadcasts.sent
            .filter {
                it.updateCase == UpdateCase.PLAYER_PERMISSIONS
            }.map { it.playerPermissions.playerUuid } shouldContainExactly
            listOf(online.toString())
        broadcasts.sent.clear()
        sync.resyncAll()
        broadcasts.sent shouldBe emptyList()
    }

    @Test
    fun `a resync never puts back an older copy that an announcement replaced meanwhile`() {
        val newer = byteArrayOf(42)
        // The announcement lands after the resync took its snapshot but before it writes.
        val racing =
            object : GroupStore by f.groupStore {
                override fun find(id: GroupId) =
                    f.groupStore.find(id).also { readModels.put(ReadModelKind.GROUP, id.value, newer) }
            }
        val resync = syncOf(racing)

        resync.resyncAll()

        readModels.get(ReadModelKind.GROUP, "lobby")?.toList() shouldBe newer.toList()
        broadcasts.sent.none { it.updateCase == UpdateCase.GROUP } shouldBe true
    }

    // Two replicas may announce changes of two groups at once, and each writes the whole list.
    @Test
    fun `a list read before another change does not hide it`() {
        val arena = group(id = "arena")
        val racing =
            object : GroupStore by f.groupStore {
                private var raced = false

                override fun findAll() =
                    f.groupStore.findAll().also {
                        if (raced) return@also
                        raced = true
                        f.groupStore.create(arena)
                        handler.handle(change("arena") { setGroup(entity("arena")) })
                    }
            }
        val other = syncOf(racing)

        other.group(GroupId("lobby"))

        groupList() shouldContainExactly listOf("arena", "bedwars", "lobby")
    }

    @Test
    fun `a resync keeps the profiles of online players from expiring`() {
        val online = UUID.randomUUID()
        players.recordSeen(online, "Alex", f.clock.instant(), PlayerRank(online, "default", null))
        sessions.put(PlayerSession(online, "Alex", UUID.randomUUID(), null, "default", 0, f.clock.instant()))
        permissions.publish(online)
        val key = ValkeyKeys.readModel(ReadModelKind.PLAYER_PROFILE, online.toString())
        TestValkey.connection.sync().pexpire(key, 1_000)

        sync.resyncAll()

        TestValkey.connection.sync().pttl(key) shouldBeGreaterThan 60_000
    }

    @Test
    fun `a group created while a resync runs keeps its read models`() {
        val arena = group(id = "arena")
        val racing =
            object : GroupStore by f.groupStore {
                override fun findAll() =
                    f.groupStore.findAll().also {
                        if (f.groupStore.find(arena.id) == null) {
                            f.groupStore.create(arena)
                            sync.group(arena.id)
                        }
                    }
            }
        val resync = syncOf(racing)

        resync.resyncAll()

        readModels.get(ReadModelKind.GROUP, "arena").shouldNotBeNull()
        readModels.get(ReadModelKind.ACTIVE_TEMPLATE, "arena").shouldNotBeNull()
        broadcasts.sent.none { it.group.groupId == "arena" && it.group.deleted } shouldBe true
    }

    @Test
    fun `a resync broadcasts NPCs that changed while an announcement was lost`() {
        sync.resyncAll()
        broadcasts.sent.clear()
        val npc = Npc(UUID(7, 1), GroupId("lobby"), Location("world", 0.0, 64.0, 0.0), title = "Shop")
        npcs.create(npc)

        sync.resyncAll()

        broadcasts.sent.single().updateCase shouldBe UpdateCase.NPC
    }

    @Test
    fun `a resync tells only servers whose portals changed, and forgets those of a group that is gone`() {
        sync.resyncAll()
        broadcasts.sent.clear()
        readModels.put(ReadModelKind.PORTALS_BY_GROUP, "gone", byteArrayOf(1))
        portals.create(portal("lobby"))

        sync.resyncAll()
        sync.resyncAll()

        broadcasts.sent
            .single()
            .portals.groupId shouldBe "lobby"
        readModels.get(ReadModelKind.PORTALS_BY_GROUP, "gone") shouldBe null
    }

    private fun portal(group: String) =
        Portal(
            UUID(7, 2),
            GroupId(group),
            "gate",
            PortalPlace(PortalKind.END, "world", 0, 64, 0, PortalShape(listOf("#"))),
            PortalTarget(GroupId("bedwars"), null),
        )
}
