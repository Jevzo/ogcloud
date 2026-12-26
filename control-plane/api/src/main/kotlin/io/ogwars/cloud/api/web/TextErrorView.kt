package io.ogwars.cloud.api.web

import io.ogwars.cloud.text.TextError
import io.ogwars.cloud.text.TextErrorCode

/** What is wrong where in a text (D-0205); saves answer the same in their problem's `textErrors`. */
data class TextErrorView(
    val code: TextErrorCode,
    /** A UTF-16 index into the text, as JavaScript counts it. */
    val offset: Int,
    /** The UTF-16 units it covers; 0 where something is missing. */
    val length: Int,
    /** In English, for logs; the dashboard says it in its own words from [code]. */
    val reason: String,
) {
    companion object {
        fun of(error: TextError) = TextErrorView(error.code, error.offset, error.length, error.reason)
    }
}
