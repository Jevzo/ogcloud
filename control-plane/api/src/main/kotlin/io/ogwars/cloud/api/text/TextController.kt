package io.ogwars.cloud.api.text

import io.ogwars.cloud.api.audit.NotAudited
import io.ogwars.cloud.api.web.AnyCaller
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.TextErrorView
import io.ogwars.cloud.text.Decoration
import io.ogwars.cloud.text.ParseResult
import io.ogwars.cloud.text.Span
import io.ogwars.cloud.text.TextField
import io.ogwars.cloud.text.legacySpans
import io.ogwars.cloud.text.spans
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class TextPreviewRequest(
    /** The text as it would be stored, in the tag format (D-0200). */
    val text: String,
    /** The text it is for, which decides its placeholders and how older clients see it. */
    val field: TextField,
    /** Plain text for some of the field's placeholders in place of their samples, such as a player's name (D-0238). */
    val values: Map<String, String>? = null,
)

/** One stretch of the preview with one colour (`#rrggbb`, or null for the client's default) and its decorations. */
data class TextSpanView(
    val text: String,
    val color: String?,
    val bold: Boolean,
    val italic: Boolean,
    val underlined: Boolean,
    val strikethrough: Boolean,
    val obfuscated: Boolean,
)

/**
 * How a valid text looks: to 1.16+ clients, and to older ones in the nearest named colours (D-0204), with gradients
 * collapsed and cut where 1.8 caps the length. Texts every client reads as legacy text show that in both.
 */
data class TextRendering(
    val modern: List<TextSpanView>,
    val legacy: List<TextSpanView>,
)

/** The errors that keep the text from being saved or, when it has none, how it looks. */
data class TextPreview(
    val errors: List<TextErrorView>,
    val rendering: TextRendering?,
    /** The placeholders the field offers, without braces, so editors can insert them (D-0200). */
    val placeholders: List<String>,
) {
    init {
        require(errors.isEmpty() == (rendering != null)) { "A preview has either errors or a rendering" }
    }
}

/** Previews in-game texts for the dashboard, which parses no tags itself (D-0202). */
@Tag(name = ApiArea.TEXTS)
@RestController
@RequestMapping("/api/v1/text")
class TextController {
    /**
     * How a text looks once saved, its placeholders filled with the given values or samples. It reads and changes
     * nothing, so any caller may ask and it is not audited.
     */
    @Operation(summary = "Check and render an in-game text")
    @AnyCaller
    @NotAudited
    @PostMapping("/preview")
    fun preview(
        @RequestBody request: TextPreviewRequest,
    ): TextPreview {
        val field = request.field
        val placeholders = field.samples.keys.toList()
        val values = request.values.orEmpty()
        val unknown = values.keys - field.samples.keys
        require(unknown.isEmpty()) { "${unknown.joinToString()} is no placeholder of $field" }
        require(values.values.all { it.length <= TextField.MAX_LENGTH }) {
            "a value holds at most ${TextField.MAX_LENGTH} characters"
        }
        return when (val result = field.parse(request.text)) {
            is ParseResult.Invalid -> {
                TextPreview(result.errors.map(TextErrorView::of), null, placeholders)
            }

            is ParseResult.Valid -> {
                val filled = field.samples + values
                require(values.isEmpty() || result.text.lengthWith(filled) <= MAX_FILLED_LENGTH) {
                    "with these values the text has more than $MAX_FILLED_LENGTH characters"
                }
                val text = result.text.fill(filled)
                val legacy = text.legacySpans(field.collapsesOnLegacy, field.legacyMaxLength).map { it.toView() }
                val modern = if (field.legacyOnly) legacy else text.spans().map { it.toView() }
                TextPreview(emptyList(), TextRendering(modern, legacy), placeholders)
            }
        }
    }

    private companion object {
        /** Every letter comes back with its colour, so a value repeated hundreds of times would fill the memory. */
        const val MAX_FILLED_LENGTH = 4 * TextField.MAX_LENGTH
    }
}

private fun Span.toView() =
    TextSpanView(
        text,
        color?.hex,
        Decoration.BOLD in decorations,
        Decoration.ITALIC in decorations,
        Decoration.UNDERLINED in decorations,
        Decoration.STRIKETHROUGH in decorations,
        Decoration.OBFUSCATED in decorations,
    )
