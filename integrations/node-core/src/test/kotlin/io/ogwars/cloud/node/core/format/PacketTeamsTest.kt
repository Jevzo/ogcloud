package io.ogwars.cloud.node.core.format

import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.NamedColor
import io.ogwars.cloud.text.RichText
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.UUID

class PacketTeamsTest {
    private data class Viewer(
        val id: UUID,
        val name: String,
    )

    private val viewer = Viewer(UUID.randomUUID(), "Steve")
    private val sent = mutableListOf<Pair<String, TeamChange>>()
    private val inGame = mutableSetOf<String>()
    private val teams =
        PacketTeams<Viewer>(Viewer::id, { _, entry -> entry in inGame }) { player, change ->
            sent += player.name to change
        }
    private val red = Color.Hex(0xff5555)

    @Test
    fun `a team is created once per viewer in the nearest named colour, then entries join and move`() {
        teams.open(viewer)
        teams.place(viewer, "Steve", "0100admin", RichText.plain("[A] "), red)
        teams.place(viewer, "Alex", "0100admin", RichText.plain("[A] "), red)
        teams.place(viewer, "Alex", "0200default", RichText.plain(""), null)

        sent shouldContainExactly
            listOf(
                "Steve" to TeamChange.Create("0100admin", TeamLook(RichText.plain("[A] "), NamedColor.RED), "Steve"),
                "Steve" to TeamChange.Join("0100admin", "Alex"),
                "Steve" to TeamChange.Create("0200default", TeamLook(RichText.plain(""), NamedColor.WHITE), "Alex"),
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
    fun `a player in a team of the game's own stays there, and is released once`() {
        teams.open(viewer)
        inGame += "Alex"
        teams.place(viewer, "Alex", "0100admin", RichText.plain("[A] "), red)
        sent shouldBe emptyList()
        teams.released(viewer, "Alex") shouldBe false

        inGame -= "Alex"
        teams.released(viewer, "Alex") shouldBe true
        teams.released(viewer, "Alex") shouldBe false

        // Taken after the rank's team was sent, as a game does when it starts.
        inGame += "Steve"
        teams.released(viewer, "Steve") shouldBe false
        inGame -= "Steve"
        teams.released(viewer, "Steve") shouldBe true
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
}
