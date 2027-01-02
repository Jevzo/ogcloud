package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.api.Person
import io.ogwars.cloud.examples.core.party.Move
import io.ogwars.cloud.examples.core.party.PartyOfPlayers
import io.ogwars.cloud.examples.core.party.Place
import io.ogwars.cloud.examples.core.party.planMove
import io.ogwars.cloud.examples.core.party.successor
import io.ogwars.cloud.examples.core.player.Somebody
import io.ogwars.cloud.sdk.GameState
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.Optional
import java.util.UUID

class PartyRulesTest {
    private val lobby = Place("l-1", "lobby-1", "lobby", 10, 50, GameState.LOBBY)
    private val target = Place("b-1", "bedwars-1", "bedwars", 0, 8, GameState.LOBBY)
    private val owner = person("Owner", "l-1")

    private fun person(
        name: String,
        server: String?,
    ): Person = Somebody(UUID.randomUUID(), name, server != null, Optional.ofNullable(server))

    private fun move(
        target: Place,
        others: List<Person>,
        vararg places: Place,
    ) = planMove(
        PartyOfPlayers(UUID.randomUUID(), owner.id, listOf(owner) + others, Optional.empty()),
        target,
        listOf(lobby, target) + places,
    )

    @Test
    fun `everybody who is free follows`() {
        val alex = person("Alex", "l-1")
        val playing = person("Playing", "b-2")
        val others = listOf(alex, playing, person("Away", null), person("There", "b-1"))
        move(target, others, target.copy(serverId = "b-2", state = GameState.INGAME)) shouldBe
            Move.Go(target, listOf(alex), listOf(playing))
    }

    @Test
    fun `a party without followers needs no room`() {
        move(target.copy(players = 8), emptyList()) shouldBe Move.Go(target.copy(players = 8), emptyList(), emptyList())
    }

    @Test
    fun `the whole party goes to the fullest server of the group that has room for it`() {
        val others = List(3) { person("Friend$it", "l-1") }
        val full = target.copy(players = 5)
        val places =
            arrayOf(
                target.copy(serverId = "b-2", players = 1),
                target.copy(serverId = "b-3", players = 4),
                target.copy(serverId = "b-4", players = 4, state = GameState.INGAME),
                target.copy(serverId = "b-5", players = 5),
                target.copy(serverId = "s-1", group = "skywars"),
            )
        move(full, others, *places) shouldBe Move.Go(places[1], others, emptyList())
        move(full.copy(players = 4), others, *places) shouldBe Move.Go(full.copy(players = 4), others, emptyList())
    }

    @Test
    fun `without room anywhere a server has to start, unless none could ever hold them`() {
        val full = target.copy(players = 7)
        move(full, List(7) { person("Friend$it", "l-1") }) shouldBe Move.NeedsServer("bedwars", 8)
        move(full, List(8) { person("Friend$it", "l-1") }) shouldBe Move.TooMany(8, 9)
    }

    @Test
    fun `nobody starts a server to watch a running round`() {
        val others = listOf(person("Alex", "l-1"))
        val running = target.copy(players = 7, state = GameState.INGAME)
        move(running, others) shouldBe Move.NoRoomToWatch(running, others)
        move(running.copy(players = 6), others) shouldBe Move.Go(running.copy(players = 6), others, emptyList())
    }

    @Test
    fun `the party goes to who is there, in the order they joined`() {
        val (away, first, second) = listOf(person("Away", null), person("First", "l-1"), person("Second", "l-1"))
        successor(listOf(away, first, second)) shouldBe first
        successor(listOf(away)) shouldBe away
        successor(emptyList()) shouldBe null
    }
}
