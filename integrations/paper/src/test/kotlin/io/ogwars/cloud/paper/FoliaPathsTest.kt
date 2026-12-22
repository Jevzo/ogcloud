package io.ogwars.cloud.paper

import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.toComponent
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import net.kyori.adventure.text.format.NamedTextColor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import java.time.Duration
import java.util.UUID

class FoliaPathsTest {
    private val server = MockBukkit.mock()
    private val viewer = server.addPlayer("Steve")
    private val sent = mutableListOf<Pair<String, TeamChange>>()
    private val teams = PacketTeams { player, change -> sent += player.name to change }

    @AfterEach
    fun unmock() = MockBukkit.unmock()

    @Test
    fun `a team is created once per viewer, then entries join and move`() {
        teams.open(viewer)
        teams.place(viewer, "Steve", "0100admin", RichText.plain("[A] "), Color.Hex(0xff5555))
        teams.place(viewer, "Alex", "0100admin", RichText.plain("[A] "), Color.Hex(0xff5555))
        teams.place(viewer, "Alex", "0200default", RichText.plain(""), null)

        val admin = TeamLook(RichText.plain("[A] ").toComponent(), NamedTextColor.RED)
        sent shouldContainExactly
            listOf(
                "Steve" to TeamChange.Create("0100admin", admin, "Steve"),
                "Steve" to TeamChange.Join("0100admin", "Alex"),
                "Steve" to TeamChange.Leave("0100admin", "Alex"),
                "Steve" to
                    TeamChange.Create(
                        "0200default",
                        TeamLook(RichText.plain("").toComponent(), NamedTextColor.WHITE),
                        "Alex",
                    ),
            )
    }

    @Test
    fun `a changed look updates the team before the entry joins`() {
        teams.open(viewer)
        teams.place(viewer, "Steve", "0100admin", RichText.plain("[A] "), null)
        teams.place(viewer, "Alex", "0100admin", RichText.plain("[Admin] "), null)

        sent.map { it.second::class } shouldContainExactly
            listOf(TeamChange.Create::class, TeamChange.Update::class, TeamChange.Join::class)
    }

    @Test
    fun `closing removes every team the viewer holds, and a forgotten viewer gets nothing`() {
        teams.open(viewer)
        teams.place(viewer, "Steve", "0100admin", RichText.plain(""), null)
        sent.clear()

        teams.close(viewer)
        sent shouldContainExactly listOf("Steve" to TeamChange.Remove("0100admin"))

        sent.clear()
        teams.open(viewer)
        teams.forget(viewer)
        teams.place(viewer, "Steve", "0100admin", RichText.plain(""), null)
        sent shouldBe emptyList()
    }

    @Test
    fun `heartbeats report the slowest region holding players, and full speed without any`() {
        val samples = RegionSamples(Duration.ofSeconds(10)) { now }
        samples.tps() shouldBe 20.0
        samples.mspt() shouldBe 0.0

        val steve = UUID.randomUUID()
        val alex = UUID.randomUUID()
        samples.record(steve, 19.5, 30.0)
        samples.record(alex, 20.03, 4.0)
        samples.tps() shouldBe 19.5
        samples.mspt() shouldBe 30.0

        samples.keep(setOf(alex))
        samples.tps() shouldBe 20.0
        samples.mspt() shouldBe 4.0
    }

    @Test
    fun `a region that stops answering falls behind from then on`() {
        val samples = RegionSamples(Duration.ofSeconds(10)) { now }
        samples.record(UUID.randomUUID(), 20.0, 5.0)

        now += Duration.ofSeconds(10).toNanos()
        samples.tps() shouldBe 20.0
        samples.mspt() shouldBe 5.0

        now += Duration.ofSeconds(30).toNanos()
        samples.tps() shouldBe 5.0
        samples.mspt() shouldBe 30_000.0
    }

    private var now = 0L
}
