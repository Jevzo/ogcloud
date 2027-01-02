package io.ogwars.cloud.examples.proxy

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration

class FriendsTest {
    private val network = TestProxies()
    private val steve = network.first.joins("Steve")
    private val alex = network.second.joins("Alex")

    private fun line(text: String) = "[Network] $text"

    @Test
    fun `a request crosses the proxies and its button answers it`() {
        steve.types("/friend add alex")
        steve.read() shouldContainExactly listOf(line("You asked Alex to be your friend."))
        alex.buttons() shouldContainExactly listOf("/friend accept Steve", "/friend deny Steve")
        alex.read() shouldContainExactly listOf(line("Steve wants to be your friend. [Accept] [Deny]"))

        alex.types("/friend accept Steve")
        alex.read() shouldContainExactly listOf(line("You and Steve are friends now."))
        steve.read() shouldContainExactly listOf(line("You and Alex are friends now."))
        steve.types("/friend remove Alex")
        steve.read() shouldContainExactly listOf(line("You and Alex are not friends any more."))
        alex.read() shouldBe emptyList()
    }

    @Test
    fun `whatever does not go says why`() {
        steve.types("/friend add Nobody")
        steve.types("/friend accept Alex")
        steve.types("/friend jump Alex")
        steve.types("/friend add")
        steve.read() shouldContainExactly
            listOf(
                line("Nobody by that name was ever here."),
                line("That player did not ask you."),
                line("You are not friends with that player."),
                "- /friend add <player> Ask somebody to be your friend",
            )
        steve.types("/friend")
        steve.read().size shouldBe 9
    }

    @Test
    fun `friends hear when somebody comes and goes, unless they do not want to`() {
        network.befriend(steve, alex)
        alex.leaves()
        steve.read() shouldContainExactly listOf(line("- Alex is offline."))
        val back = network.first.joins("Alex", id = alex.id)
        steve.read() shouldContainExactly listOf(line("+ Alex is online."))

        steve.types("/friend toggle messages")
        steve.read() shouldContainExactly listOf(line("You do not read when friends come and go. [Turn on]"))
        back.leaves()
        steve.read() shouldBe emptyList()
    }

    @Test
    fun `a moderator who hides is gone for their friends`() {
        val mod = network.second.joins("Mod", "ogcloud.mod.vanish")
        network.tick()
        network.befriend(steve, mod, alex)

        network.cloud.hidden += mod.id
        network.tick()
        steve.read() shouldContainExactly listOf(line("- Mod is offline."))
        steve.types("/friend jump Mod")
        steve.types("/msg Mod Hello")
        steve.read() shouldContainExactly listOf(line("That player is not online."), line("That player is not online."))
        mod.leaves()
        steve.read() shouldBe emptyList()

        val hiding = network.first.joins("Mod", "ogcloud.mod.vanish", id = mod.id)
        network.tick()
        steve.read() shouldBe emptyList()
        network.cloud.hidden -= mod.id
        network.tick()
        steve.read() shouldContainExactly listOf(line("+ Mod is online."))
        hiding.leaves()
        steve.read() shouldContainExactly listOf(line("- Mod is offline."))
    }

    @Test
    fun `the list shows who is there, and where`() {
        network.befriend(steve, alex, *Array(10) { network.second.joins("Player$it") })
        alex.goes("l-1")
        network.second.players
            .last()
            .leaves()
        steve.read()
        steve.types("/friend list")
        val list = steve.read()
        list.first() shouldBe line("Your friends: 10 online of 11")
        list[1] shouldBe "- ● Alex lobby-l-1 [Jump]"
        list.last() shouldBe "Page 1 of 2 [Next]"
        steve.types("/friend list 2")
        steve.read()[1] shouldBe "- ● Player9"
    }

    @Test
    fun `somebody who comes back reads who asked meanwhile`() {
        alex.leaves()
        steve.types("/friend add Alex")
        val back = network.first.joins("Alex", id = alex.id)
        back.read() shouldContainExactly listOf(line("Friend requests waiting for you: 1 [Show]"))
        back.types("/friend requests")
        back.read() shouldContainExactly listOf(line("1 want to be your friend:"), "- Steve [Accept] [Deny]")
        back.tabs("/friend accept ") shouldContainExactly listOf("Steve")
    }

    @Test
    fun `a jump goes to the friend, also into a running round, but not into a full server`() {
        network.befriend(steve, alex)
        val game = network.cloud.add("b-1", "bedwars", 8, 7)
        alex.goes("b-1")
        steve.types("/friend jump Alex")
        steve.server shouldBe "b-1"
        steve.read() shouldContainExactly listOf(line("Off to Alex."))
        steve.types("/friend jump Alex")
        steve.read() shouldContainExactly listOf(line("You are on the same server already."))

        steve.goes("l-1")
        game.players = 8
        network.clock.pass(Duration.ofSeconds(5))
        steve.types("/friend jump Alex")
        alex.types("/friend toggle jumps")
        steve.types("/friend jump Alex")
        steve.read() shouldContainExactly
            listOf(line("That server is full."), line("That player does not want friends to jump to them."))
        steve.server shouldBe "l-1"
    }

    @Test
    fun `tab offers what fits`() {
        network.befriend(steve, alex)
        steve.tabs("/friend r") shouldContainExactly listOf("remove", "requests")
        steve.tabs("/friend remove ") shouldContainExactly listOf("Alex")
        steve.tablist[alex.id] = null
        steve.tabs("/friend add a") shouldContainExactly listOf("Alex")
    }

    @Test
    fun `a menu on a server runs the command for its player`() {
        network.befriend(steve, alex)
        io.ogwars.cloud.examples.core
            .Signals(network.cloud.channels)
            .apply {
                ask(alex.id, "friend remove Steve")
                ask(alex.id, "stop")
            }
        alex.read() shouldContainExactly listOf(line("You and Steve are not friends any more."))
    }
}
