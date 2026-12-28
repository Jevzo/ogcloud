package io.ogwars.cloud.legacy

import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.runtime.NodeIdentity
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.Visibility
import io.ogwars.cloud.sdk.GroupType
import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.NamedColor
import io.ogwars.cloud.text.RichText
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo.Action
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.event.player.AsyncPlayerChatEvent
import org.bukkit.event.player.PlayerLoginEvent
import org.bukkit.scoreboard.Scoreboard
import org.bukkit.scoreboard.Team
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.util.UUID

class LegacyRulesTest {
    private val messages = Messages.load()
    private val steve =
        mockk<Player> {
            every { uniqueId } returns UUID.randomUUID()
            every { name } returns "Steve"
        }
    private val mainBoard = mockk<Scoreboard>()
    private val admins =
        PermissionGroup
            .newBuilder()
            .setPermissionGroupId("admin")
            .setChatPrefix("<red><bold>[Admin] ")
            .setNameFormat("<red>{name}")
            .setTabPrefix("<red><bold>[Administrator] ")
            .build()

    private fun teamPrefix(
        tabPrefix: String,
        nameColor: Color?,
    ): String {
        val prefix = slot<String>()
        val team =
            mockk<Team> {
                every { setPrefix(capture(prefix)) } just Runs
                every { addEntry("Steve") } just Runs
            }
        val board =
            mockk<Scoreboard> {
                every { getEntryTeam("Steve") } returns null
                every { getTeam("0100admin") } returns team
            }
        teamsOn(board).place(steve, "Steve", "0100admin", RichText.parseValid(tabPrefix), nameColor)
        return prefix.captured
    }

    /** Steve's teams, opened on [board]. */
    private fun teamsOn(board: Scoreboard): ScoreboardTeams {
        val server = mockk<Server>()
        every { server.scoreboardManager.newScoreboard } returns board
        every { server.scoreboardManager.mainScoreboard } returns mainBoard
        every { steve.scoreboard = any() } answers { every { steve.scoreboard } returns firstArg() }
        return ScoreboardTeams(server).apply { open(steve) }
    }

    @Test
    fun `a board that a plugin gave the player is left alone`() {
        val ours = mockk<Scoreboard>()
        val game = mockk<Scoreboard>()
        every { ours.getEntryTeam("Steve")?.removeEntry("Steve") } returns true
        val teams = teamsOn(ours)
        steve.scoreboard = game

        teams.leave(steve, "Steve")
        teams.close(steve)

        verify(exactly = 0) { game.getEntryTeam(any()) }
        steve.scoreboard shouldBe game
        teams.open(steve)
        teams.close(steve)
        steve.scoreboard shouldBe mainBoard
    }

    @Test
    fun `team prefixes end with the name's colour and fit 1_8's 16 characters, cut before it`() {
        teamPrefix("<gray>[VIP] ", NamedColor.RED) shouldBe "§7[VIP] §c"
        teamPrefix("<red><bold>[Administrator] ", NamedColor.RED) shouldBe "§c§l[Administr§c"
        teamPrefix("<red>[Admin]123456", NamedColor.RED) shouldBe "§c[Admin]12345§c"
        teamPrefix("<red>[Admin]123456", null) shouldBe "§c[Admin]123456"
    }

    @Test
    fun `gradients in a team prefix take their first colour, so it fits (D-0204)`() {
        teamPrefix("<gradient:#ff5555:#5555ff>[VIP]</gradient> ", Color.Hex(0x55ff55)) shouldBe "§c[VIP]§r §a"
    }

    @Test
    fun `chat puts the rank's head in the format and keeps the typed message as it is`() {
        val runtime =
            mockk<ServerRuntime> {
                every { messages } returns this@LegacyRulesTest.messages
                every { texts } returns StoredTexts()
                every { network.settings.permissionSystemEnabled } returns true
                every { permissions.rank(steve.uniqueId) } returns Rank(PlayerProfile.getDefaultInstance(), admins)
            }
        val event = AsyncPlayerChatEvent(true, steve, "100% <green>hi", mutableSetOf())

        LegacyChat(runtime).onChat(event)

        // The catalog's suffix is <gray>: <white>, so the message continues in white.
        event.format shouldBe "§c§l[Admin] §cSteve§7: §r§f%2\$s"
        String.format(event.format, "Steve", event.message).endsWith("100% <green>hi") shouldBe true
    }

    @Test
    fun `logins beyond the group's players per server are refused, below it the server's own limit is lifted`() {
        val online = mutableListOf<Player>()
        val server = mockk<Server> { every { onlinePlayers } answers { online } }
        val runtime =
            mockk<ServerRuntime> {
                every { identity } returns NodeIdentity("s-1", "bedwars", GroupType.DYNAMIC, 2)
                every { messages } returns this@LegacyRulesTest.messages
                every { admitsPastLimit(steve.uniqueId) } returns false
            }
        val limit = PlayerLimit(server, runtime)

        fun login(serverSays: PlayerLoginEvent.Result) =
            PlayerLoginEvent(steve, "mc.example", InetAddress.getLoopbackAddress()).apply {
                result = serverSays
                limit.onLogin(this)
            }

        online += steve
        login(PlayerLoginEvent.Result.KICK_FULL).result shouldBe PlayerLoginEvent.Result.ALLOWED
        online += steve
        val refused = login(PlayerLoginEvent.Result.ALLOWED)
        refused.result shouldBe PlayerLoginEvent.Result.KICK_FULL
        refused.kickMessage shouldBe "§cThis server is full."
        // A hidden moderator takes no place.
        every { runtime.admitsPastLimit(steve.uniqueId) } returns true
        login(PlayerLoginEvent.Result.KICK_FULL).result shouldBe PlayerLoginEvent.Result.ALLOWED
    }

    @Test
    fun `a client hears nothing of a hidden player but that somebody it knew is gone`() {
        val (rita, alex) = List(2) { UUID.randomUUID() }
        val hidden = mutableSetOf(rita)
        val visibility = mockk<Visibility> { every { sees(any(), any()) } answers { secondArg<UUID>() !in hidden } }
        val clients = TablistClients(visibility)

        fun hears(
            player: UUID,
            action: Action,
        ) = clients.hears("connection", steve.uniqueId, player, action)

        listOf(Action.ADD_PLAYER, Action.UPDATE_LATENCY, Action.REMOVE_PLAYER).map { hears(rita, it) } shouldBe
            listOf(false, false, false)
        listOf(Action.UPDATE_LATENCY, Action.ADD_PLAYER, Action.REMOVE_PLAYER).map { hears(alex, it) } shouldBe
            listOf(true, true, true)

        // Whom it knew before they hid has to leave its tablist, once.
        hidden -= rita
        hears(rita, Action.ADD_PLAYER) shouldBe true
        hidden += rita
        List(2) { hears(rita, Action.REMOVE_PLAYER) } shouldBe listOf(true, false)
    }
}
