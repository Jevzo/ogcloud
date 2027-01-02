package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.core.FakeRank
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration

class PartiesTest {
    private val network = TestProxies()
    private val owner = network.first.joins("Owner", "network.party.public")
    private val alex = network.second.joins("Alex")
    private val rita = network.first.joins("Rita")
    private val everybody = listOf(owner, alex, rita)

    init {
        network.befriend(owner, alex, rita)
    }

    private fun line(text: String) = "[Network] $text"

    private fun party(vararg members: TestPlayer) {
        members.forEach {
            owner.types("/party invite ${it.name}")
            it.types("/party accept Owner")
        }
        everybody.forEach(TestPlayer::read)
    }

    @Test
    fun `an invitation crosses the proxies, and everybody hears who joined`() {
        owner.types("/party invite Alex")
        owner.read() shouldContainExactly listOf(line("You invited Alex."))
        alex.buttons() shouldContainExactly listOf("/party accept Owner", "/party deny Owner")
        alex.read() shouldContainExactly listOf(line("Owner invites you to their party. [Join] [No]"))
        alex.types("/party accept Owner")
        alex.read() shouldContainExactly listOf(line("Alex is in the party."))
        owner.read() shouldContainExactly listOf(line("Alex is in the party."))

        owner.types("/party invite Rita")
        rita.types("/party deny Owner")
        rita.read().last() shouldBe line("You turned the invitation down.")
        owner.read().last() shouldBe line("Rita does not want to join your party.")
    }

    @Test
    fun `the list has the owner first and where everybody is`() {
        party(alex, rita)
        rita.leaves()
        alex.read() shouldContainExactly listOf(line("Rita lost the connection. Their place is kept for five minutes."))
        alex.types("/party list")
        alex.read() shouldContainExactly
            listOf(line("Your party: 3"), "- ★ Owner lobby-l-1", "- Alex lobby-l-1", "- Rita offline")
        owner.read()
        network.second.joins("Rita", id = rita.id)
        alex.read() shouldContainExactly listOf(line("Rita is back."))
    }

    @Test
    fun `whoever does not come back is out, and the party goes on`() {
        party(alex, rita)
        owner.leaves()
        listOf(alex, rita).forEach(TestPlayer::read)
        repeat(6) {
            network.clock.pass(Duration.ofMinutes(1))
            network.tick()
        }
        alex.read() shouldContainExactly
            listOf(
                line("Owner did not come back and is no longer in the party."),
                line("The party belongs to Alex now."),
            )
    }

    @Test
    fun `leaving, kicking, passing on and ending`() {
        party(alex, rita)
        alex.types("/party kick Rita")
        alex.read() shouldContainExactly listOf(line("Only the owner of the party can do that."))
        owner.types("/party kick Rita")
        rita.read() shouldContainExactly listOf(line("You were kicked from the party."))
        alex.read() shouldContainExactly listOf(line("Rita was kicked from the party."))

        owner.types("/party promote Alex")
        alex.read() shouldContainExactly listOf(line("The party belongs to Alex now."))
        owner.read()
        owner.types("/party leave")
        owner.read() shouldContainExactly listOf(line("You left the party."))
        alex.read() shouldContainExactly listOf(line("Owner left the party."))
        alex.types("/party disband")
        alex.read() shouldContainExactly listOf(line("The party is over."))
    }

    @Test
    fun `a public party is announced on the owner's server, once a minute`() {
        val stranger = network.second.joins("Stranger")
        network.cloud.add("b-1", "bedwars", 8)
        val elsewhere = network.second.joins("Elsewhere", at = "b-1")
        alex.types("/party public")
        alex.read().first() shouldBe line("Play together. Write to your party with /p.")
        owner.types("/party announce")
        owner.read() shouldContainExactly listOf(line("You are not in a party. Invite a friend with /party invite."))

        owner.types("/party public")
        owner.types("/party announce")
        owner.types("/party announce")
        owner.read().last() shouldBe line("You can announce your party once a minute.")
        stranger.read() shouldContainExactly listOf(line("Owner has a party with 1 in it. [Join]"))
        elsewhere.read() shouldBe emptyList()

        owner.types("/party announce")
        network.clock.pass(Duration.ofMinutes(1))
        owner.types("/party announce")
        val join = stranger.buttons().single()
        stranger.types(join)
        stranger.read().last() shouldBe line("Stranger is in the party.")
        owner.types("/party private")
        elsewhere.types(join)
        elsewhere.read() shouldContainExactly listOf(line("No party has that code."))
    }

    @Test
    fun `members see each other marked in the tablist, and nobody else does`() {
        network.cloud.ranks[alex.id] = FakeRank("vip", "", "<gold>VIP ", "<gold>{name}")
        network.clock.pass(Duration.ofMinutes(1))
        everybody.forEach { viewer -> (everybody - viewer).forEach { viewer.tablist[it.id] = null } }
        party(alex)
        network.tick()

        fun seen(
            viewer: TestPlayer,
            other: TestPlayer,
        ) = viewer.tablist[other.id]?.let(TestPlayer.PLAIN::serialize)
        seen(owner, alex) shouldBe "VIP Alex [Party]"
        seen(alex, owner) shouldBe "Owner [Party]"
        listOf(seen(rita, alex), seen(owner, rita)) shouldBe listOf(null, null)

        alex.types("/party leave")
        network.tick()
        listOf(seen(owner, alex), seen(alex, owner)) shouldBe listOf(null, null)
    }

    @Test
    fun `a party that changed without a word is found out`() {
        owner.tablist[alex.id] = null
        party(alex)
        network.tick()
        (owner.tablist[alex.id] == null) shouldBe false
        network.cloud.channels.silent = true
        alex.types("/party leave")
        network.tick()
        network.tick()
        owner.tablist[alex.id] shouldBe null
    }
}
