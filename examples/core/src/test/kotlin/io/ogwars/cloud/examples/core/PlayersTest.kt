package io.ogwars.cloud.examples.core

import io.ogwars.cloud.examples.core.TestNetwork.Companion.PROXY
import io.ogwars.cloud.examples.core.player.Switch
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.Optional
import java.util.UUID

class PlayersTest {
    private val network = TestNetwork()
    private val players = network.players
    private val steve = network.joined("Steve")

    private fun find(name: String = "Steve") = network.run { players.named(it, name) }

    private fun profile(player: UUID = steve) = network.run { players.profiles(it, listOf(player)) }.getValue(player)

    @Test
    fun `a player is online on their server until their proxy signs them off`() {
        find().online shouldBe true
        find().serverId shouldBe Optional.empty()
        network.run { players.moved(it, steve, PROXY, "s-1") }
        find("sTEVE").serverId shouldBe Optional.of("s-1")

        network.run { players.left(it, steve, PROXY) } shouldBe true
        find().online shouldBe false
        find().serverId shouldBe Optional.empty()
        network.run { players.left(it, steve, PROXY) } shouldBe false
    }

    @Test
    fun `a proxy that dies keeps nobody online`() {
        network.clock.pass(Duration.ofMinutes(2))
        network.run { players.stillHere(it, mapOf(steve to "s-1"), PROXY) } shouldBe setOf(steve)
        find().serverId shouldBe Optional.of("s-1")
        network.clock.pass(Duration.ofMinutes(2))
        find().online shouldBe true
        network.clock.pass(Duration.ofMinutes(1))
        find().online shouldBe false
    }

    @Test
    fun `a player on another proxy already is not signed off by the one they left`() {
        network.run { players.arrived(it, steve, "Steve", "p-2", false) } shouldBe false
        network.run { players.moved(it, steve, PROXY, "s-9") }
        network.run { players.left(it, steve, PROXY) } shouldBe false
        network.run { players.stillHere(it, mapOf(steve to "s-9"), PROXY) } shouldBe emptySet()
        find().online shouldBe true
        find().serverId shouldBe Optional.empty()
    }

    @Test
    fun `playtime counts while the proxy reports, and a gap counts as three minutes at most`() {
        network.clock.pass(Duration.ofMinutes(1))
        network.run { players.stillHere(it, mapOf(steve to null), PROXY) }
        network.clock.pass(Duration.ofSeconds(30))
        network.run { players.left(it, steve, PROXY) }
        profile().playtime shouldBe Duration.ofSeconds(90)

        network.clock.pass(Duration.ofHours(5))
        network.run { players.arrived(it, steve, "Steve", PROXY, false) } shouldBe true
        network.clock.pass(Duration.ofHours(5))
        network.run { players.left(it, steve, PROXY) }
        profile().playtime shouldBe Duration.ofSeconds(90) + Duration.ofMinutes(3)
    }

    @Test
    fun `nobody sees a moderator who hides`() {
        network.run { players.hide(it, steve, true) } shouldBe true
        network.run { players.hide(it, steve, true) } shouldBe false
        find().online shouldBe false
    }

    @Test
    fun `a name belongs to whoever had it last`() {
        network.clock.pass(Duration.ofDays(40))
        val other = network.joined("steve")
        find().id shouldBe other
        network.refused(Reason.UNKNOWN_PLAYER) { players.named(it, "Nobody") }
    }

    @Test
    fun `every switch is on until somebody turns it over`() {
        network.run { players.toggle(it, steve, Switch.JUMPS) } shouldBe false
        network.run { players.switches(it, steve) } shouldContainExactly
            mapOf(Switch.REQUESTS to true, Switch.MESSAGES to true, Switch.JUMPS to false)
        network.run { players.toggle(it, steve, Switch.JUMPS) } shouldBe true
    }

    @Test
    fun `a profile counts friends and those who are there`() {
        val (alex, rita) = listOf("Alex", "Rita").map(network::joined)
        network.befriend(steve, alex, rita)
        network.run { players.left(it, rita, PROXY) }
        network.run { network.purse.give(it, steve, 250) }

        with(profile()) { listOf(name, coins, friends, friendsOnline) } shouldBe listOf("Steve", 250L, 2, 1)
        with(profile(network.joined("Alone"))) { listOf(friends, friendsOnline) } shouldBe listOf(0, 0)
        network.run { players.profiles(it, listOf(UUID.randomUUID())) } shouldBe emptyMap()
    }
}
