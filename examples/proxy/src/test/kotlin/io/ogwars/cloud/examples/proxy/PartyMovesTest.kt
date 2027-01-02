package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.sdk.GameState
import io.ogwars.cloud.sdk.ServerState
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration

class PartyMovesTest {
    private val network = TestProxies()
    private val cloud = network.cloud
    private val owner = network.first.joins("Owner")
    private val alex = network.second.joins("Alex")
    private val rita = network.first.joins("Rita")
    private val everybody = listOf(owner, alex, rita)

    init {
        network.befriend(owner, alex, rita)
        listOf(alex, rita).forEach {
            owner.types("/party invite ${it.name}")
            it.types("/party accept Owner")
        }
        cloud.add("b-1", "bedwars", 8)
        cloud.add("l-2", "lobby", 50)
        everybody.forEach(TestPlayer::read)
    }

    private fun line(text: String) = "[Network] $text"

    private fun servers() = everybody.map { it.server }

    /** Lets the two seconds pass that the list of servers is kept for. */
    private fun later() = network.clock.pass(Duration.ofSeconds(3))

    @Test
    fun `the party follows its owner to a game, but not to a lobby`() {
        owner.goes("l-2") shouldBe "l-2"
        servers() shouldContainExactly listOf("l-2", "l-1", "l-1")
        owner.goes("b-1")
        servers() shouldContainExactly listOf("b-1", "b-1", "b-1")
        alex.read() shouldContainExactly listOf(line("Owner takes you along to bedwars-b-1."))
        owner.goes("l-1")
        servers() shouldContainExactly listOf("l-1", "b-1", "b-1")
    }

    @Test
    fun `a member goes alone`() {
        alex.goes("b-1")
        servers() shouldContainExactly listOf("l-1", "b-1", "l-1")
        owner.read() shouldBe emptyList()
    }

    @Test
    fun `whoever plays a round stays, and can follow later`() {
        cloud.add("s-1", "skywars", 8, state = GameState.INGAME)
        alex.goes("s-1")
        owner.goes("b-1")
        servers() shouldContainExactly listOf("b-1", "s-1", "b-1")
        alex.buttons() shouldContainExactly listOf("/party follow")
        alex.read() shouldContainExactly
            listOf(line("Owner went to bedwars-b-1. You stay for the rest of your round. [Follow]"))
        alex.types("/party follow")
        servers() shouldContainExactly listOf("b-1", "b-1", "b-1")
    }

    @Test
    fun `a server that is too full is swapped for another of its group`() {
        cloud.servers.getValue("b-1").players = 6
        cloud.add("b-2", "bedwars", 8, 2)
        later()
        owner.goes("b-1") shouldBe "b-2"
        servers() shouldContainExactly listOf("b-2", "b-2", "b-2")
        alex.read() shouldContainExactly
            listOf(
                line("bedwars-b-1 has too little room for the party, so you all go to bedwars-b-2."),
                line("Owner takes you along to bedwars-b-2."),
            )
    }

    @Test
    fun `without room a server starts, the owner waits in the lobby, and then all go`() {
        cloud.servers.getValue("b-1").players = 6
        cloud.add("s-1", "skywars", 8)
        later()
        owner.goes("s-1")
        listOf(alex, rita).forEach { it.goes("l-1") }
        everybody.forEach(TestPlayer::read)

        owner.goes("b-1")
        servers() shouldContainExactly listOf("l-1", "l-1", "l-1")
        cloud.requested shouldContainExactly listOf("bedwars")
        val starts =
            "No server of bedwars has room for 3 right now, so a new one starts. " +
                "You go there as soon as it runs."
        everybody.forEach { it.read() shouldContainExactly listOf(line(starts)) }

        owner.goes("b-1") shouldBe "l-1"
        owner.read() shouldContainExactly listOf(line("The server of bedwars for your party still starts."))
        val server = cloud.add("new-1", "bedwars", 8).also { it.state = ServerState.STARTING }
        network.tick()
        servers() shouldContainExactly listOf("l-1", "l-1", "l-1")
        server.state = ServerState.RUNNING
        later()
        network.tick()
        servers() shouldContainExactly listOf("new-1", "new-1", "new-1")
        cloud.requested.size shouldBe 1
    }

    @Test
    fun `an owner who goes elsewhere meanwhile is not fetched back`() {
        cloud.servers.getValue("b-1").players = 6
        cloud.add("s-1", "skywars", 8)
        later()
        owner.goes("b-1")
        owner.goes("s-1")
        cloud.add("new-1", "bedwars", 8)
        later()
        network.tick()
        servers() shouldContainExactly listOf("s-1", "s-1", "s-1")
    }

    @Test
    fun `a server that never runs is given up, and one that cannot start is not waited for`() {
        cloud.servers.getValue("b-1").players = 6
        later()
        owner.goes("b-1")
        everybody.forEach(TestPlayer::read)
        repeat(5) {
            network.clock.pass(Duration.ofMinutes(1))
            network.tick()
        }
        owner.read() shouldContainExactly listOf(line("The server of bedwars for your party did not start. Try again."))

        cloud.refusal = "The group runs its maximum"
        owner.goes("b-1") shouldBe "l-1"
        owner.read() shouldContainExactly
            listOf(
                line("No server of bedwars has room for 3 right now, and no other can start. Try again later."),
            )
        alex.read() shouldBe emptyList()
    }

    @Test
    fun `a party that no server could hold is told so`() {
        cloud.add("d-1", "duels", 2)
        later()
        owner.goes("d-1") shouldBe "l-1"
        owner.read() shouldContainExactly listOf(line("Your 3 players do not fit: a server there has 2 places."))
        cloud.requested shouldBe emptyList()
    }

    @Test
    fun `a running round without room for all is watched alone`() {
        cloud.add("s-1", "skywars", 8, 6, GameState.INGAME)
        later()
        owner.goes("s-1") shouldBe "s-1"
        servers() shouldContainExactly listOf("s-1", "l-1", "l-1")
        alex.read() shouldContainExactly
            listOf(line("Owner watches skywars-s-1, which has no room for the whole party."))
    }

    @Test
    fun `nobody follows a moderator who hides`() {
        val mod = network.first.joins("Mod", "ogcloud.mod.vanish")
        network.tick()
        network.befriend(mod, alex)
        alex.types("/party leave")
        mod.types("/party invite Alex")
        alex.types("/party accept Mod")
        cloud.hidden += mod.id
        network.tick()
        mod.goes("b-1")
        alex.server shouldBe "l-1"
    }
}
