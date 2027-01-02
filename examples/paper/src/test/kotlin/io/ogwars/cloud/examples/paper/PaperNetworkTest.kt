package io.ogwars.cloud.examples.paper

import io.ogwars.cloud.examples.core.FakeChannels
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.Refusal
import io.ogwars.cloud.examples.core.Signals
import io.ogwars.cloud.examples.core.TestClock
import io.ogwars.cloud.examples.core.TestDatabase
import io.ogwars.cloud.examples.core.friend.FriendBook
import io.ogwars.cloud.examples.core.party.PartyBook
import io.ogwars.cloud.examples.core.player.Players
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CompletionException

class PaperNetworkTest {
    private val clock = TestClock()
    private val database = TestDatabase.migrated()
    private val channels = FakeChannels()
    private val network = PaperNetwork(database, Signals(channels), clock)
    private val game = SampleGame(network)
    private val steve = player("Steve")
    private val alex = player("Alex")

    private fun player(name: String) =
        UUID.randomUUID().also { id ->
            database.run { Players(clock).arrived(it, id, name, "p-1", false) }.join()
        }

    @Test
    fun `a game counts its rounds and pays its players`() {
        game.start().join()
        game.end(steve, mapOf(steve to 2, alex to 3)).join()
        game.end(steve, mapOf(alex to 1)).join()

        game.best().join().map { it.name to it.value } shouldContainExactly listOf("Steve" to 2L)
        network.coins.balance(steve).join() shouldBe 110
        network.coins.balance(alex).join() shouldBe 20
        network.coins.take(alex, 25).join() shouldBe false
        network.coins.give(alex, 5).join() shouldBe 25
        network.stats
            .modes()
            .join()
            .map { it.title } shouldContainExactly listOf("Sample")
    }

    @Test
    fun `friends and parties are there to read`() {
        val friends = FriendBook(clock)
        val parties = PartyBook(clock, friends, UUID::randomUUID) { "ABCDE" }
        database.run { friends.ask(it, steve, alex) }.join()
        network.friends
            .requests(alex)
            .join()
            .map { it.name } shouldContainExactly listOf("Steve")
        game.team(alex).join() shouldBe 1

        database
            .run {
                friends.accept(it, alex, steve)
                parties.invite(it, steve, alex)
                parties.accept(it, alex, steve)
            }.join()
        network.friends
            .of(alex)
            .join()
            .map { it.name } shouldContainExactly listOf("Steve")
        game.team(alex).join() shouldBe 2
        network.profiles
            .of(listOf(steve, UUID.randomUUID()))
            .join()
            .mapValues { it.value.friendsOnline } shouldBe
            mapOf(steve to 1)
    }

    @Test
    fun `a menu has the proxy run a command`() {
        val sent = mutableListOf<String>()
        channels.subscribe("examples.network") { sent += it.payload().decodeToString() }
        network.run(steve, "friend list")
        sent shouldContainExactly listOf("""{"player":"$steve","command":"friend list"}""")
    }

    @Test
    fun `nothing is paid to somebody who never was here`() {
        val error = shouldThrow<CompletionException> { network.coins.give(UUID.randomUUID(), 5).join() }
        (error.cause as Refusal).reason shouldBe Reason.UNKNOWN_PLAYER
    }
}
