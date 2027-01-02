package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.core.TestNetwork.Companion.PROXY
import io.ogwars.cloud.examples.core.data.Database
import io.ogwars.cloud.examples.core.data.update
import io.ogwars.cloud.examples.core.friend.FriendBook
import io.ogwars.cloud.examples.core.player.Switch
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

class FriendBookTest {
    private val network = TestNetwork()
    private val friends = network.friends
    private val steve = network.joined("Steve")
    private val alex = network.joined("Alex")

    private fun namesOf(player: UUID) = network.run { friends.of(it, player) }.map { it.name }

    @Test
    fun `a request becomes a friendship once it is taken`() {
        network.run { friends.ask(it, steve, alex) } shouldBe false
        network.refused(Reason.ALREADY_ASKED) { friends.ask(it, steve, alex) }
        network.run { friends.requests(it, alex) }.map { it.name } shouldContainExactly listOf("Steve")
        namesOf(alex) shouldBe emptyList()

        network.run { friends.accept(it, alex, steve) }
        namesOf(steve) shouldContainExactly listOf("Alex")
        namesOf(alex) shouldContainExactly listOf("Steve")
        network.run { friends.requests(it, alex) } shouldBe emptyList()
        network.refused(Reason.ALREADY_FRIENDS) { friends.ask(it, alex, steve) }
    }

    @Test
    fun `two who ask each other are friends`() {
        network.run { friends.ask(it, steve, alex) }
        network.run { friends.ask(it, alex, steve) } shouldBe true
        namesOf(steve) shouldContainExactly listOf("Alex")
    }

    @Test
    fun `a request can be denied or taken back, and a friendship ends for both`() {
        network.run { friends.ask(it, steve, alex) }
        network.run { friends.deny(it, alex, steve) }
        network.refused(Reason.NO_REQUEST) { friends.accept(it, alex, steve) }

        network.run { friends.ask(it, steve, alex) }
        network.run { friends.remove(it, steve, alex) }
        network.refused(Reason.NO_REQUEST) { friends.deny(it, alex, steve) }

        network.befriend(steve, alex)
        network.run { friends.remove(it, alex, steve) }
        namesOf(steve) shouldBe emptyList()
        network.refused(Reason.NOT_FRIENDS) { friends.remove(it, alex, steve) }
    }

    @Test
    fun `nobody asks themselves, strangers to the network or somebody who wants no requests`() {
        network.refused(Reason.YOURSELF) { friends.ask(it, steve, steve) }
        network.refused(Reason.UNKNOWN_PLAYER) { friends.ask(it, steve, UUID.randomUUID()) }
        network.run { network.players.toggle(it, alex, Switch.REQUESTS) }
        network.refused(Reason.TAKES_NO_REQUESTS) { friends.ask(it, steve, alex) }
    }

    @Test
    fun `255 friends are the most, also when many accept at once`() {
        fill(steve, FriendBook.MAX_FRIENDS - 1)
        val asking = List(4) { network.joined("Late$it") }
        asking.forEach { late -> network.run { friends.ask(it, late, steve) } }

        Executors.newFixedThreadPool(asking.size).use { threads ->
            val proxies = Database(network.database.source, threads)
            val answers = asking.map { late -> proxies.run { friends.accept(it, steve, late) } }
            CompletableFuture.allOf(*answers.toTypedArray()).handle { _, _ -> }.join()
            answers.count { !it.isCompletedExceptionally } shouldBe 1
        }
        namesOf(steve).size shouldBe FriendBook.MAX_FRIENDS
        network.refused(Reason.YOUR_FRIENDS_FULL) { friends.ask(it, steve, alex) }
        network.run { friends.ask(it, alex, steve) }
        network.refused(Reason.THEIR_FRIENDS_FULL) {
            it.update("UPDATE friend_requests SET sender = receiver, receiver = sender WHERE sender = ?", alex)
            friends.accept(it, alex, steve)
        }
    }

    @Test
    fun `50 open requests are the most`() {
        network.run { connection ->
            repeat(FriendBook.MAX_REQUESTS) {
                val id = UUID.randomUUID()
                network.players.arrived(connection, id, "Player$it", PROXY, false)
                friends.ask(connection, steve, id)
            }
        }
        network.refused(Reason.TOO_MANY_REQUESTS) { friends.ask(it, steve, alex) }
        network.clock.pass(Duration.ofDays(31))
        network.run(friends::cleanUp)
        network.run { friends.ask(it, steve, alex) } shouldBe false
    }

    @Test
    fun `friends who are there come first, and only those who want to hear of a player do`() {
        val (rita, zoe) = listOf("Rita", "Zoe").map(network::joined)
        network.befriend(steve, alex, rita, zoe)
        network.run { network.players.left(it, alex, PROXY) }
        network.run { network.players.toggle(it, zoe, Switch.MESSAGES) }

        namesOf(steve) shouldContainExactly listOf("Rita", "Zoe", "Alex")
        network.run { friends.listeners(it, steve) } shouldContainExactly listOf(rita)
    }

    private fun fill(
        player: UUID,
        number: Int,
    ) = network.run { connection ->
        repeat(number) {
            val id = UUID.randomUUID()
            network.players.arrived(connection, id, "Friend$it", PROXY, false)
            friends.ask(connection, id, player)
            friends.accept(connection, player, id)
        }
    }
}
