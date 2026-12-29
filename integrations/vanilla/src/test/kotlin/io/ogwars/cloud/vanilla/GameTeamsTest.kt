package io.ogwars.cloud.vanilla

import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.node.core.format.PacketTeams
import io.ogwars.cloud.node.core.format.Tablist
import io.ogwars.cloud.node.core.format.TablistPlayers
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.Visibility
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action
import net.minecraft.world.scores.PlayerTeam
import net.minecraft.world.scores.Scoreboard
import org.junit.jupiter.api.Test
import java.util.UUID

/** Rank teams beside a game's own, on Minecraft's scoreboard: the client's throws where a client disconnects. */
class GameTeamsTest {
    private data class Person(
        val id: UUID,
        val name: String,
    )

    /** What one client holds, changed by packets as the client's own handler does. */
    private class Client {
        val board = Scoreboard()

        fun handle(packet: ClientboundSetPlayerTeamPacket) {
            val team =
                if (packet.teamAction ==
                    Action.ADD
                ) {
                    board.addPlayerTeam(packet.name)
                } else {
                    board.getPlayerTeam(packet.name)
                }
            if (team == null) return
            packet.players.forEach {
                if (packet.playerAction == Action.ADD) board.addPlayerToTeam(it, team)
                if (packet.playerAction == Action.REMOVE) board.removePlayerFromTeam(it, team)
            }
            if (packet.teamAction == Action.REMOVE) board.removePlayerTeam(team)
        }
    }

    private val steve = Person(UUID.randomUUID(), "Steve")
    private val alex = Person(UUID.randomUUID(), "Alex")
    private val online = mutableListOf(steve, alex)
    private val clients = mapOf(steve to Client(), alex to Client())
    private val admins = PermissionGroup.newBuilder().setPermissionGroupId("admin").build()
    private val visibility =
        mockk<Visibility> {
            every { isHidden(any()) } returns false
            every { sees(any(), any()) } returns true
        }
    private val rankTeam = Tablist.teamName(admins)

    /** The server's scoreboard, which tells every client of its changes. */
    private val server =
        object : Scoreboard() {
            override fun addPlayerToTeam(
                player: String,
                team: PlayerTeam,
            ): Boolean = super.addPlayerToTeam(player, team).also { tell(player, team, Action.ADD) }

            override fun removePlayerFromTeam(
                player: String,
                team: PlayerTeam,
            ) {
                super.removePlayerFromTeam(player, team)
                tell(player, team, Action.REMOVE)
            }

            override fun onTeamAdded(team: PlayerTeam) =
                everyone(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true))

            private fun tell(
                player: String,
                team: PlayerTeam,
                action: Action,
            ) = everyone(ClientboundSetPlayerTeamPacket.createPlayerPacket(team, player, action))

            private fun everyone(packet: ClientboundSetPlayerTeamPacket) = clients.values.forEach { it.handle(packet) }
        }
    private val tablist =
        TeamTablist(
            object : TablistPlayers<Person> {
                override fun online() = online.toList()

                override fun id(player: Person) = player.id

                override fun name(player: Person) = player.name
            },
            PacketTeams(Person::id, { _, entry -> server.getPlayersTeam(entry) != null }) { viewer, change ->
                clients.getValue(viewer).handle(change.packet())
            },
            StoredTexts(),
            { visibility },
        ) { Rank(PlayerProfile.getDefaultInstance(), admins) }
    private val game = server.addPlayerTeam("red")

    private fun teamsOfSteve() = clients.values.map { it.board.getPlayersTeam(steve.name)?.name }.distinct()

    @Test
    fun `a game's team wins over the rank's, which comes back once the game is over`() {
        tablist.enable(true)
        teamsOfSteve() shouldBe listOf(rankTeam)

        server.addPlayerToTeam(steve.name, game)
        tablist.refresh(steve)
        tablist.settle()
        teamsOfSteve() shouldBe listOf("red")

        server.removePlayerFromTeam(steve.name, game)
        tablist.settle()
        teamsOfSteve() shouldBe listOf(rankTeam)
    }

    @Test
    fun `nobody is disconnected when a player a game took into its team changes rank or leaves`() {
        tablist.enable(true)
        server.addPlayerToTeam(steve.name, game)
        server.removePlayerFromTeam(steve.name, game)

        // Neither the rank's team nor the game's holds Steve on the clients now.
        tablist.refresh(steve)
        server.addPlayerToTeam(steve.name, game)
        online -= steve
        tablist.remove(steve)

        teamsOfSteve() shouldBe listOf("red")
    }
}
