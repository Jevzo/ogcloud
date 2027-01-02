package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.api.Mode
import io.ogwars.cloud.examples.api.Round
import io.ogwars.cloud.examples.core.Reason
import io.ogwars.cloud.examples.core.stats.Purse
import io.ogwars.cloud.examples.core.stats.ScoreBook
import io.ogwars.cloud.examples.core.text.Texts
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class StatsTest {
    private val network = TestProxies()
    private val steve = network.first.joins("Steve")
    private val admin = network.second.joins("Admin", "network.coins.admin")
    private val scores = ScoreBook(network.clock, Purse())

    private fun line(text: String) = "[Network] $text"

    private fun register(id: String) {
        val mode = Mode(id, id.uppercase(), mapOf("wins" to "Wins", "kills" to "Kills"), "wins")
        network.database.run { scores.register(it, mode) }.join()
    }

    @Test
    fun `everybody sees their own coins, and only admins change those of others`() {
        admin.types("/coins add Steve 100")
        admin.types("/coins remove Steve 30")
        admin.types("/coins remove Steve 300")
        admin.types("/coins Steve")
        admin.types("/coins add Steve -5")
        admin.read() shouldContainExactly
            listOf(
                line("Steve has 100 coins."),
                line("Steve has 70 coins."),
                line("That player has fewer coins."),
                line("Steve has 70 coins."),
                line("/coins <player> or /coins add|remove|set <player> <coins>"),
            )
        steve.types("/coins set Steve 1000")
        steve.read() shouldContainExactly listOf(line("You have 70 coins."))
    }

    @Test
    fun `stats and the board of a mode`() {
        steve.types("/stats")
        steve.read() shouldContainExactly listOf(line("There are no stats yet: no game mode was played."))
        register("bedwars")
        network.database.run { scores.finish(it, Round("bedwars").count(steve.id, "wins", 3)) }.join()

        admin.types("/stats bedwars Steve")
        admin.types("/top")
        admin.types("/top bedwars month")
        admin.read() shouldContainExactly
            listOf(
                line("Steve in BEDWARS:"),
                "- Wins: 3 (this month 3)",
                "- Kills: 0 (this month 0)",
                line("The best in BEDWARS, by Wins:"),
                "1. Steve 3",
                line("The best in BEDWARS this month, by Wins:"),
                "1. Steve 3",
            )
        register("skywars")
        steve.types("/stats")
        steve.buttons() shouldContainExactly listOf("/stats bedwars", "/stats skywars")
        steve.read()
        steve.types("/top chess")
        steve.read() shouldContainExactly listOf(line("There is no such game mode."))
        steve.tabs("/top s") shouldContainExactly listOf("skywars")
    }

    @Test
    fun `every reason has its words`(
        @TempDir folder: Path,
    ) {
        val texts = Texts.read(folder, NetworkProxy::class.java)
        Reason.entries.map { "refused.${it.key}" }.filterNot(texts.keys::contains) shouldBe emptyList()
    }
}
