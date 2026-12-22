package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.format.TeamChange
import io.ogwars.cloud.node.core.format.TeamLook
import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.NamedColor
import io.ogwars.cloud.text.RichText
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import net.minecraft.network.chat.TextColor
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.world.scores.TeamColor
import org.junit.jupiter.api.Test
import java.util.Optional

class TextsAndTeamsTest {
    @Test
    fun `tag text keeps its colours and decorations as Minecraft's own component`() {
        val parts =
            RichText.parseValid("<red>Red <bold><#ff8800>Bold</bold></red> plain").toMinecraft().siblings

        parts.map { it.string } shouldContainExactly listOf("Red ", "Bold", " plain")
        parts[0].style.color shouldBe TextColor.parseColor("red").getOrThrow()
        parts[1].style.color shouldBe TextColor.fromRgb(0xff8800)
        parts[1].style.isBold shouldBe true
        parts[2].style.color shouldBe null
    }

    @Test
    fun `teams name their members in the nearest named colour, white without one`() {
        teamColor(Color.Hex(0xff5555)) shouldBe TeamColor.RED
        teamColor(NamedColor.GOLD) shouldBe TeamColor.GOLD
        teamColor(null) shouldBe TeamColor.WHITE
    }

    @Test
    fun `a created team carries its look and first member, and members join and leave by name`() {
        val look = TeamLook(RichText.parseValid("<red>[A] "), Color.Hex(0xff5555))

        val created = TeamChange.Create("0100admin", look, "Steve").packet()
        created.name shouldBe "0100admin"
        created.players shouldContainExactly listOf("Steve")
        created.teamAction shouldBe ClientboundSetPlayerTeamPacket.Action.ADD
        val parameters = created.parameters.get()
        parameters.playerPrefix.string shouldBe "[A] "
        parameters.color shouldBe Optional.of(TeamColor.RED)

        val joined = TeamChange.Join("0100admin", "Alex").packet()
        joined.playerAction shouldBe ClientboundSetPlayerTeamPacket.Action.ADD
        joined.players shouldContainExactly listOf("Alex")
        TeamChange.Leave("0100admin", "Alex").packet().playerAction shouldBe
            ClientboundSetPlayerTeamPacket.Action.REMOVE
        TeamChange.Remove("0100admin").packet().teamAction shouldBe ClientboundSetPlayerTeamPacket.Action.REMOVE
    }
}
