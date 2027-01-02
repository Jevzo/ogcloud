package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.core.FakeRank
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ChatsTest {
    private val network = TestProxies()
    private val steve = network.first.joins("Steve")
    private val alex = network.second.joins("Alex")
    private val stranger = network.first.joins("Stranger")

    init {
        network.befriend(steve, alex)
    }

    @Test
    fun `friends write to each other across the proxies, and answer`() {
        steve.types("/msg alex How are <red>you?")
        steve.read() shouldContainExactly listOf("[You → Alex] How are <red>you?")
        alex.read() shouldContainExactly listOf("[Steve → You] How are <red>you?")
        alex.types("/r Fine")
        alex.read() shouldContainExactly listOf("[You → Steve] Fine")
        steve.read() shouldContainExactly listOf("[Alex → You] Fine")
        steve.types("/r Good")
        alex.read() shouldContainExactly listOf("[Steve → You] Good")
    }

    @Test
    fun `nobody writes to strangers, themselves, somebody who is offline or nobody`() {
        steve.types("/msg Stranger Hello")
        steve.types("/msg Steve Hello")
        steve.types("/msg Alex")
        steve.types("/r Hello")
        alex.leaves()
        steve.read()
        steve.types("/msg Alex Hello")
        steve.read() shouldContainExactly listOf("[Network] That player is not online.")
        stranger.read() shouldBe emptyList()
    }

    @Test
    fun `OgCloud has the say in what goes out, once for each message and reader`() {
        network.cloud.banned += "idiot"
        steve.types("/msg Alex idiot")
        steve.types("/party invite Alex")
        alex.types("/party accept Steve")
        listOf(steve, alex).forEach(TestPlayer::read)
        steve.types("/p idiot")
        steve.types("/p Hello")
        alex.read() shouldContainExactly listOf("[Party] Steve: Hello")
        steve.read() shouldContainExactly listOf("[Party] Steve: Hello")
        network.cloud.asked.map { it.second } shouldContainExactly listOf("idiot", "idiot", "Hello")
        (network.cloud.asked[0].third == "Alex") shouldBe true
    }

    @Test
    fun `the party chat needs a party and a text`() {
        steve.types("/p Hello")
        steve.types("/p")
        steve.read() shouldContainExactly
            listOf(
                "[Network] You are not in a party. Invite a friend with /party invite.",
                "[Network] Write to your party with /p <text>.",
            )
    }

    @Test
    fun `names carry the colours of their rank`() {
        network.cloud.ranks[steve.id] = FakeRank("vip", "", "<gold>VIP ", "<gold>*{name}*")
        network.clock.pass(java.time.Duration.ofMinutes(2))
        steve.types("/msg Alex Hello")
        alex.read() shouldContainExactly listOf("[*Steve* → You] Hello")
    }
}
