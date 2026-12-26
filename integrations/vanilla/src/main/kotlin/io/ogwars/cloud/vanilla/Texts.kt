package io.ogwars.cloud.vanilla

import io.ogwars.cloud.text.Color
import io.ogwars.cloud.text.Decoration
import io.ogwars.cloud.text.NamedColor
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.Span
import io.ogwars.cloud.text.spans
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.world.scores.TeamColor

/** The text as Minecraft's own component; the proxy's Via plugins downsample it for older clients (D-0204). */
fun RichText.toMinecraft(): MutableComponent {
    val line = Component.empty()
    spans().forEach { line.append(Component.literal(it.text).withStyle(style(it))) }
    return line
}

/** Named colours keep their names, which Minecraft shares with the tag format. */
fun Color.toMinecraft(): TextColor =
    when (this) {
        is NamedColor -> TextColor.parseColor(tag).getOrThrow()
        is Color.Hex -> TextColor.fromRgb(rgb)
    }

/** The named colour as a team takes it. */
fun NamedColor.toTeamColor(): TeamColor = checkNotNull(TeamColor.byName(tag)) { "Minecraft has no team colour $tag" }

private fun style(span: Span): Style =
    span.decorations.fold(
        span.color?.let { Style.EMPTY.withColor(it.toMinecraft()) } ?: Style.EMPTY,
    ) { style, decoration ->
        when (decoration) {
            Decoration.BOLD -> style.withBold(true)
            Decoration.ITALIC -> style.withItalic(true)
            Decoration.UNDERLINED -> style.withUnderlined(true)
            Decoration.STRIKETHROUGH -> style.withStrikethrough(true)
            Decoration.OBFUSCATED -> style.withObfuscated(true)
        }
    }
