package io.ogwars.cloud.paper

import io.ogwars.cloud.bukkit.BukkitPlayers
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.node.core.format.Tablist
import io.ogwars.cloud.node.core.format.TeamChange
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.text.Color
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.papermc.paper.chat.ChatRenderer
import io.papermc.paper.event.player.AsyncChatEvent
import net.kyori.adventure.chat.SignedMessage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import java.util.UUID

class PaperAdapterTest {
    private val server = MockBukkit.mock()
    private val steve = server.addPlayer("Steve")
    private val admins =
        PermissionGroup
            .newBuilder()
            .setPermissionGroupId("admin")
            .setChatPrefix("<red>[Admin] ")
            .setNameFormat("<gradient:#ff5555:#5555ff>{name}</gradient>")
            .setTabPrefix("<gradient:#000000:#ffffff>[A]</gradient>")
            .build()
    private val ranks = mutableMapOf<UUID, Rank>()
    private val runtime =
        mockk<ServerRuntime> {
            every { messages } returns Messages.load()
            every { texts } returns StoredTexts()
            every { network.settings.permissionSystemEnabled } returns true
            every { permissions.rank(any()) } answers { ranks[firstArg()] }
        }

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    private fun chat(
        typed: Component,
        suffix: String? = null,
    ): Component {
        val group = suffix?.let { admins.toBuilder().setChatSuffix(it).build() } ?: admins
        ranks[steve.uniqueId] = Rank(PlayerProfile.getDefaultInstance(), group)
        val event =
            AsyncChatEvent(
                false,
                steve,
                mutableSetOf(),
                ChatRenderer.defaultRenderer(),
                typed,
                typed,
                mockk<SignedMessage>(),
            )
        PaperChat(runtime).onChat(event)
        return event.renderer().render(steve, steve.displayName(), event.message(), steve)
    }

    @Test
    fun `players are watched on Paper too, whose events miss the moves of those who ride`() {
        val plugin = MockBukkit.createMockPlugin()
        val watched = mutableListOf<String>()
        PaperLine(plugin, folia = false).watchPlayers { watched += "Paper: ${it.name}" }
        PaperLine(plugin, folia = true).watchPlayers { watched += "Folia: ${it.name}" }

        server.scheduler.performTicks(20)

        watched.toSet() shouldBe setOf("Paper: Steve", "Folia: Steve")
    }

    @Test
    fun `chat shows the rank's head and keeps typed tags literal`() {
        val rendered = chat(Component.text("<green>hi"))
        PlainTextComponentSerializer.plainText().serialize(rendered) shouldBe "[Admin] Steve: <green>hi"
    }

    @Test
    fun `the typed message continues in the head's end colour unless it has one of its own`() {
        // The catalog's suffix is <gray>: <white>.
        chat(Component.text("hi")).children().last().color() shouldBe NamedTextColor.WHITE
        chat(Component.text("hi"), suffix = " <#123456>» ").children().last().color() shouldBe TextColor.color(0x123456)
        chat(Component.text("hi"), suffix = " <gray>»</gray> ").children().last().color() shouldBe null
        chat(Component.text("hi", NamedTextColor.AQUA)).children().last().color() shouldBe NamedTextColor.AQUA
    }

    @Test
    fun `teams name their members in the nearest named colour, white without one`() {
        teamColor(Color.Hex(0xff5555)) shouldBe NamedTextColor.RED
        teamColor(null) shouldBe NamedTextColor.WHITE
    }

    @Test
    fun `rank teams never touch the server's scoreboards, as each change there rebuilds every locator bar`() {
        val alex = server.addPlayer("Alex")
        ranks[steve.uniqueId] = Rank(PlayerProfile.getDefaultInstance(), admins)
        val main = server.scoreboardManager.mainScoreboard
        val told = mutableListOf<Player>()

        TeamTablist(
            BukkitPlayers(server),
            packetTeams(folia = false) { to, _ -> told += to },
            StoredTexts(),
        ) { ranks[it] }.enable(true)

        told.toSet() shouldBe setOf(steve, alex)
        listOf(steve, alex).map { it.scoreboard } shouldBe listOf(main, main)
        main.teams shouldBe emptySet()
    }

    @Test
    fun `a player whom the viewer's own board has in a team keeps it, and is given back a second after it ends`() {
        ranks[steve.uniqueId] = Rank(PlayerProfile.getDefaultInstance(), admins)
        val games = server.scoreboardManager.newScoreboard
        val red = games.registerNewTeam("red").apply { addEntry("Steve") }
        steve.scoreboard = games
        val changes = mutableListOf<TeamChange>()
        val tablist =
            TeamTablist(
                BukkitPlayers(server),
                packetTeams(folia = false) { _, change -> changes += change },
                StoredTexts(),
            ) { ranks[it] }
        PaperLine(MockBukkit.createMockPlugin(), folia = false).everySecond(tablist::settle)

        tablist.enable(true)
        server.scheduler.performTicks(20)
        changes shouldBe emptyList()

        red.removeEntry("Steve")
        server.scheduler.performTicks(20)
        changes.map { it.team } shouldBe listOf(Tablist.teamName(admins))
    }
}
