package io.ogwars.cloud.bukkit

import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.node.core.format.PacketTeams
import io.ogwars.cloud.node.core.format.Tablist
import io.ogwars.cloud.node.core.format.TeamChange
import io.ogwars.cloud.node.core.format.TeamLook
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.forwarding.ForwardingTokens
import io.ogwars.cloud.node.core.permission.Decision
import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.Sight
import io.ogwars.cloud.text.NamedColor
import io.ogwars.cloud.text.RichText
import com.destroystokyo.paper.event.player.PlayerHandshakeEvent
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.logging.Logger

/** The shared code is built against the 1.8 API and runs here on Paper's, the newest line it must work on. */
class BackendListenersTest {
    private val server = MockBukkit.mock()
    private val steve = server.addPlayer("Steve")
    private val admins =
        PermissionGroup
            .newBuilder()
            .setPermissionGroupId("admin")
            .setWeight(900)
            .setTabPrefix("<red>[Admin] ")
            .addPermissions("vip.fly")
            .build()
    private val ranks = mutableMapOf<UUID, Rank>()
    private val hidden = mutableSetOf<UUID>()
    private val runtime =
        mockk<ServerRuntime>(relaxed = true) {
            every { messages } returns Messages.load()
            every { network.settings.permissionSystemEnabled } returns true
            every { permissions.rank(any()) } answers { ranks[firstArg()] }
            every { visibility.isHidden(any()) } answers { firstArg<UUID>() in hidden }
            every { visibility.sees(any(), any()) } answers { secondArg<UUID>() !in hidden }
            every { permissions.decide(any(), any(), any()) } answers {
                if (ranks[firstArg()]?.grants(secondArg()) == true) Decision.ALLOW else Decision.DENY
            }
        }
    private val changes = mutableListOf<Pair<Player, TeamChange>>()
    private val tablist =
        TeamTablist(
            BukkitPlayers(server),
            PacketTeams(Player::getUniqueId, { _, _ -> false }) { to, change -> changes += to to change },
            StoredTexts(),
            { runtime.visibility },
        ) { ranks[it] }
    private val sight = mockk<Sight<Player>>(relaxed = true)
    private val listeners =
        BackendListeners(
            runtime,
            ForwardingTokens(Path.of("tokens"), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)) { "known\n" },
            tablist,
            sight,
            Logger.getAnonymousLogger(),
        )

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    @Test
    fun `forwarded logins with a known token fill in the player, others fail`() {
        val player = UUID.randomUUID()
        val accepted = PlayerHandshakeEvent(handshake(player, "known"), "10.0.0.5", false)
        val forged = PlayerHandshakeEvent(handshake(player, "forged"), "10.0.0.5", false)

        // Through the server, which finds the listener by its annotation: without it every login would pass.
        server.pluginManager.registerEvents(listeners, MockBukkit.createMockPlugin())
        listOf(accepted, forged).forEach { server.scheduler.executeAsyncEvent(it).get() }

        // The server uses the event's data only while it is not cancelled; otherwise it parses the raw
        // handshake itself, token included.
        accepted.isCancelled shouldBe false
        accepted.isFailed shouldBe false
        accepted.uniqueId shouldBe player
        accepted.socketAddressHostname shouldBe "203.0.113.7"
        forged.isFailed shouldBe true
    }

    @Test
    fun `a handshake that cannot be checked fails instead of passing unchecked`() {
        val player = UUID.randomUUID()
        val nullName =
            PlayerHandshakeEvent(handshake(player, "known").replace("\"bungeeguard-token\"", "null"), "10.0.0.5", false)
        val unreadable =
            BackendListeners(
                runtime,
                ForwardingTokens(Path.of("tokens"), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)) {
                    throw java.io.IOException("not mounted")
                },
                tablist,
                sight,
                Logger.getAnonymousLogger(),
            )
        val noTokens = PlayerHandshakeEvent(handshake(player, "known"), "10.0.0.5", false)

        listeners.onHandshake(nullName)
        unreadable.onHandshake(noTokens)

        nullName.isFailed shouldBe true
        noTokens.isFailed shouldBe true
    }

    @Test
    fun `a refusal that goes wrong still refuses`() {
        val broken = mockk<ServerRuntime> { every { messages } throws IllegalStateException("not loaded") }
        val forged = PlayerHandshakeEvent(handshake(UUID.randomUUID(), "forged"), "10.0.0.5", false)
        val tokens = ForwardingTokens(Path.of("tokens"), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)) { "known\n" }

        shouldThrow<IllegalStateException> {
            BackendListeners(broken, tokens, tablist, sight, Logger.getAnonymousLogger()).onHandshake(forged)
        }

        forged.isFailed shouldBe true
    }

    @Test
    fun `once OgCloud stops, as in a reload, ranks grant nothing until it starts again`() {
        steve.addAttachment(MockBukkit.createMockPlugin(), "other.plugin", true)
        PermissionInjector.inject(steve) { _, _ -> Decision.ALLOW }

        PermissionInjector.remove(steve)

        steve.hasPermission("vip.fly") shouldBe false
        steve.hasPermission("other.plugin") shouldBe true
        PermissionInjector.inject(steve) { _, node -> if (node == "vip.build") Decision.ALLOW else Decision.DENY }
        steve.hasPermission("vip.fly") shouldBe false
        steve.hasPermission("vip.build") shouldBe true
    }

    @Test
    fun `a joining player holds OgCloud's nodes on top of Bukkit's and is announced`() {
        ranks[steve.uniqueId] = Rank(PlayerProfile.getDefaultInstance(), admins)

        listeners.onJoin(PlayerJoinEvent(steve, Component.empty()))

        steve.hasPermission("vip.fly") shouldBe true
        steve.hasPermission("vip.build") shouldBe false
        verifyOrder {
            sight.joined(steve)
            runtime.joined(steve.uniqueId)
        }
    }

    @Test
    fun `the server knows from the login itself whether the player hides`() {
        val event = PlayerHandshakeEvent(handshake(steve.uniqueId, "known"), "10.0.0.5", false)

        listeners.onHandshake(event)

        verify { runtime.arriving(match { it.uuid == steve.uniqueId }) }
    }

    @Test
    fun `no tablist team names a player whom its viewer cannot see`() {
        val alex = server.addPlayer("Alex")
        ranks[steve.uniqueId] = Rank(PlayerProfile.getDefaultInstance(), admins)
        hidden += steve.uniqueId
        tablist.enable(true)
        tablist.refresh(steve)
        changes shouldBe emptyList()

        // Whoever may see them from now on gets their team too.
        hidden.clear()
        every { runtime.visibility.isHidden(steve.uniqueId) } returns true
        tablist.refresh(alex)
        changes.map { it.first } shouldBe listOf(alex)
    }

    @Test
    fun `a world that is unloaded is saved, whatever reads the files`() {
        server.pluginManager.registerEvents(listeners, MockBukkit.createMockPlugin())
        val arena = server.addSimpleWorld("arena")

        server.pluginManager.callEvent(WorldUnloadEvent(arena))

        verify { runtime.unloading(BukkitWorld(arena)) }
    }

    @Test
    fun `what decided a player's permissions before OgCloud still does, including later attachments`() {
        val plugin = MockBukkit.createMockPlugin()
        // Another permission plugin's grant, made before OgCloud injects at join.
        steve.addAttachment(plugin, "other.plugin", true)

        PermissionInjector.inject(steve) { _, node -> if (node == "vip.fly") Decision.ALLOW else Decision.DENY }
        steve.addAttachment(plugin, "later.grant", true)

        steve.hasPermission("vip.fly") shouldBe true
        steve.hasPermission("other.plugin") shouldBe true
        steve.hasPermission("later.grant") shouldBe true
        steve.hasPermission("nobody.granted") shouldBe false
        // OgCloud only grants, so its DENY sets nothing of its own.
        steve.isPermissionSet("vip.fly") shouldBe true
        steve.isPermissionSet("nobody.granted") shouldBe false
    }

    @Test
    fun `tablist teams follow ranks, and no client is told to take a leaving player out`() {
        val alex = server.addPlayer("Alex")
        ranks[steve.uniqueId] = Rank(PlayerProfile.getDefaultInstance(), admins)
        tablist.enable(true)

        // Alex has no rank, so both see one team, with Steve in it.
        val team = Tablist.teamName(admins)
        val steves = TeamChange.Create(team, TeamLook(RichText.parseValid(admins.tabPrefix), NamedColor.WHITE), "Steve")
        changes shouldContainExactlyInAnyOrder listOf(steve to steves, alex to steves)
        changes.clear()

        listeners.onQuit(PlayerQuitEvent(steve, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED))
        changes shouldBe emptyList()
        verify { runtime.left(steve.uniqueId) }
    }

    private fun handshake(
        player: UUID,
        token: String,
    ) = listOf(
        "lobby",
        "203.0.113.7",
        player.toString(),
        """[{"name":"bungeeguard-token","value":"$token"}]""",
    ).joinToString("\u0000")
}
