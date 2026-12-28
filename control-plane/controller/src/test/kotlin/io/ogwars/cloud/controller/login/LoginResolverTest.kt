package io.ogwars.cloud.controller.login

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.PlayerActivity
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.consume.Events
import io.ogwars.cloud.controller.consume.PlayerActivityHandler
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.punishment.InMemoryPunishmentStore
import io.ogwars.cloud.controller.readmodel.InMemoryPermissionGroupStore
import io.ogwars.cloud.controller.readmodel.InMemoryPlayerStore
import io.ogwars.cloud.controller.readmodel.PlayerPermissions
import io.ogwars.cloud.controller.readmodel.RecordingBroadcasts
import io.ogwars.cloud.controller.readmodel.permissionGroup
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.punishment.MODERATOR
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.SessionStore
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.ogwars.cloud.livestate.ValkeySessionStore
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class LoginResolverTest {
    private val f = LifecycleFixture(listOf(group(id = "lobby")))
    private val players = InMemoryPlayerStore()
    private val punishments = InMemoryPunishmentStore(players)
    private val permissionGroups =
        InMemoryPermissionGroupStore(
            permissionGroup("default", isDefault = true),
            permissionGroup(
                "staff",
                permissions = mapOf(PermissionNodes.MAINTENANCE_BYPASS to "Join during maintenance"),
            ),
        )
    private val sessions = ValkeySessionStore(TestValkey.connection)
    private val readModels = ValkeyReadModelStore(TestValkey.connection)
    private val resolver =
        LoginResolver(players, permissionGroups, punishments, f.network, sessions, readModels, f.clock)
    private val permissions =
        PlayerPermissions(
            players,
            permissionGroups,
            punishments,
            sessions,
            readModels,
            RecordingBroadcasts(),
            f.clock,
        )
    private val activity = PlayerActivityHandler(sessions, f.events)
    private val player = UUID.randomUUID()
    private val proxyA = UUID.randomUUID()

    @Test
    fun `a first login records the player with the default rank and opens the session`() {
        val result = resolver.resolve(player, "Steve", proxyA)

        result.allowed shouldBe true
        result.profile.permissionGroupId shouldBe "default"
        sessions.get(player)?.value?.proxyId shouldBe proxyA
        PlayerProfile.parseFrom(readModels.get(ReadModelKind.PLAYER_PROFILE, player.toString())).playerName shouldBe
            "Steve"
    }

    @Test
    fun `maintenance lets only players with the bypass permission in`() {
        maintenance(on = true)
        val staff = UUID.randomUUID()
        players.recordSeen(staff, "Admin", f.clock.instant(), PlayerRank(staff, "staff", null))

        val denied = resolver.resolve(player, "Steve", proxyA)

        denied.allowed shouldBe false
        denied.kickMessage shouldBe
            f.network
                .load()
                .value.maintenanceKickMessage
        sessions.get(player) shouldBe null
        resolver.resolve(staff, "Admin", proxyA).allowed shouldBe true
    }

    @Test
    fun `with the permission system off the proxy decides about maintenance`() {
        maintenance(on = true, permissionSystem = false)

        resolver.resolve(player, "Steve", proxyA).allowed shouldBe true
    }

    @Test
    fun `an expired rank already counts as the default group`() {
        players.recordSeen(
            player,
            "Steve",
            f.clock.instant(),
            PlayerRank(player, "staff", f.clock.instant().plus(Duration.ofHours(1))),
        )
        f.clock.advance(Duration.ofHours(2))

        resolver.resolve(player, "Steve", proxyA).profile.permissionGroupId shouldBe "default"
    }

    @Test
    fun `a banned player does not get in, even past maintenance, until the ban is over`() {
        maintenance(on = true)
        players.recordSeen(player, "Steve", f.clock.instant(), PlayerRank(player, "staff", null))
        punish(PunishmentKind.BAN, Duration.ofHours(1))
        punish(PunishmentKind.BAN, Duration.ofHours(2))

        val refused = resolver.resolve(player, "Steve", proxyA)

        refused.allowed shouldBe false
        refused.ban.endsAt shouldBe
            f.clock
                .instant()
                .plus(Duration.ofHours(2))
                .toTimestamp()
        sessions.get(player) shouldBe null
        f.clock.advance(Duration.ofHours(2))
        resolver.resolve(player, "Steve", proxyA).allowed shouldBe true
    }

    @Test
    fun `an erased player is not stored again while they are banned`() {
        players.recordSeen(player, "Steve", f.clock.instant(), PlayerRank(player, "default", null))
        punish(PunishmentKind.BAN, null)
        resolver.resolve(player, "Steven", proxyA).allowed shouldBe false
        players.find(player)?.name shouldBe "Steven"
        players.delete(player)

        resolver.resolve(player, "Steven", proxyA).allowed shouldBe false

        players.find(player) shouldBe null
    }

    @Test
    fun `a muted player gets in, and their server knows`() {
        players.recordSeen(player, "Steve", f.clock.instant(), PlayerRank(player, "default", null))
        punish(PunishmentKind.MUTE, null)

        val profile = resolver.resolve(player, "Steve", proxyA).profile

        profile.mute.reason shouldBe "Rude"
        profile.hasBan() shouldBe false
        PlayerProfile.parseFrom(readModels.get(ReadModelKind.PLAYER_PROFILE, player.toString())) shouldBe profile
    }

    @Test
    fun `a ban given while the player logs in is not lost`() {
        players.recordSeen(player, "Steve", f.clock.instant(), PlayerRank(player, "default", null))
        val banning =
            object : SessionStore by sessions {
                override fun put(session: PlayerSession): PlayerSession? {
                    punish(PunishmentKind.BAN, null)
                    permissions.publish(player)
                    return sessions.put(session)
                }
            }

        val result =
            LoginResolver(players, permissionGroups, punishments, f.network, banning, readModels, f.clock)
                .resolve(player, "Steve", proxyA)

        result.profile.hasBan() shouldBe true
    }

    private fun punish(
        kind: PunishmentKind,
        duration: Duration?,
    ) = punishments.add(UUID.randomUUID(), player, MODERATOR, f.clock.instant(), null) {
        Sentence(kind, "Rude", duration)
    }

    @Test
    fun `a rank that changes while the player logs in counts at once`() {
        players.recordSeen(player, "Steve", f.clock.instant(), PlayerRank(player, "default", null))
        val promoting =
            object : SessionStore by sessions {
                override fun put(session: PlayerSession): PlayerSession? {
                    players.updateRank(PlayerRank(player, "staff", null))
                    permissions.publish(player)
                    return sessions.put(session)
                }
            }

        val result =
            LoginResolver(players, permissionGroups, punishments, f.network, promoting, readModels, f.clock)
                .resolve(player, "Steve", proxyA)

        result.profile.permissionGroupId shouldBe "staff"
        sessions.get(player)?.value?.permissionGroupId shouldBe "staff"
        sessions.get(player)?.value?.rankVersion shouldBe result.profile.version
        PlayerProfile
            .parseFrom(readModels.get(ReadModelKind.PLAYER_PROFILE, player.toString()))
            .permissionGroupId shouldBe "staff"
    }

    @Test
    fun `a late disconnect from the old proxy keeps the session of a reconnect`() {
        val proxyB = UUID.randomUUID()
        val disconnectFromA: PlayerActivity = Events(f.clock).disconnected(player, proxyA)

        resolver.resolve(player, "Steve", proxyA)
        resolver.resolve(player, "Steve", proxyB)
        activity.handle(disconnectFromA)

        sessions.get(player)?.value?.proxyId shouldBe proxyB
    }

    @Test
    fun `a login on another proxy ends the ones before, once the player is in`() {
        val proxyB = UUID.randomUUID()
        val proxyC = UUID.randomUUID()
        val events = Events(f.clock)
        resolver.resolve(player, "Steve", proxyA)
        resolver.resolve(player, "Steve", proxyA)
        activity.handle(events.connected(player, proxyA))

        // B may still refuse the player, who then stays on A.
        resolver.resolve(player, "Steve", proxyB)
        resolver.resolve(player, "Steve", proxyC)
        f.events.replacedLogins shouldBe emptyList()
        activity.handle(events.connected(player, proxyC))

        f.events.replacedLogins shouldBe listOf(player to proxyA, player to proxyB)
    }

    private fun maintenance(
        on: Boolean,
        permissionSystem: Boolean = true,
    ) {
        val current = f.network.load()
        f.network.save(
            current.revision,
            current.value.copy(maintenance = on, permissionSystemEnabled = permissionSystem),
        )
    }
}
