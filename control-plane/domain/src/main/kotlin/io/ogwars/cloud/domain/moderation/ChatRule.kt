package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.punishment.ModerationSettings
import io.ogwars.cloud.domain.punishment.requireReason
import io.ogwars.cloud.text.ChatFilter
import java.time.Duration
import java.util.UUID

/** What nobody may write, and what it costs whoever keeps trying (D-0366). */
data class ChatRule(
    val id: UUID,
    /** One per network, whatever its case; also what the cases it opens are about. */
    val name: String,
    val enabled: Boolean,
    val check: ChatCheck,
    /** Without one a message is only held back. */
    val punishment: RulePunishment?,
) {
    /** Whether servers have to tell what it held back. */
    val punishes: Boolean get() = enabled && punishment != null

    /** Refuses a rule no server could judge by, before it is saved. */
    fun requireValid() {
        requireReason(name, ModerationSettings.MAX_REPORT_REASON)
        require(name == name.trim()) { "The name starts or ends with a space" }
        check.requireValid()
    }

    companion object {
        /** Every message is held against each of them. */
        const val MAX_RULES = 50
    }
}

/** What a rule looks for, with all it needs for that. */
sealed interface ChatCheck {
    fun requireValid()

    data class Words(
        /** As a [ChatFilter.Words] takes them. */
        val words: List<String>,
    ) : ChatCheck {
        override fun requireValid() {
            require(words.isNotEmpty()) { "The rule needs at least one word" }
            require(words.size <= MAX_WORDS) { "At most $MAX_WORDS words" }
            require(words.distinctBy(String::lowercase).size == words.size) { "A word stands there twice" }
            ChatFilter.Words(words)
        }
    }

    data class Links(
        /** With whatever is below them. */
        val allowed: List<String>,
    ) : ChatCheck {
        override fun requireValid() {
            require(allowed.size <= MAX_ADDRESSES) { "At most $MAX_ADDRESSES addresses" }
            allowed.forEach {
                require(ADDRESS.matches(it)) { "'$it' is no address: write it like example.com, without https://" }
            }
        }
    }

    /** The same message again. */
    data class Repeats(
        val within: Duration,
    ) : ChatCheck {
        override fun requireValid() =
            require(within.isPositive && within <= LONGEST_REPEAT) {
                "Messages can be kept apart for 1 to $MAX_REPEAT_SECONDS seconds"
            }
    }

    /** Messages of at least [letters] letters, [percent] of them capitals. */
    data class Capitals(
        val percent: Int,
        val letters: Int,
    ) : ChatCheck {
        override fun requireValid() {
            require(percent in 1..ALL) { "The share of capitals is 1 to $ALL percent" }
            require(letters in 1..MAX_LETTERS) { "The rule can start at 1 to $MAX_LETTERS letters" }
        }
    }

    companion object {
        const val MAX_WORDS = 500
        const val MAX_ADDRESSES = 100

        /** The rule for an allowed address, also published in the API contract. */
        const val ADDRESS_PATTERN = "^[^\\s/:*.]{1,63}(\\.[^\\s/:*.]{1,63}){1,8}$"
        private val ADDRESS = Regex(ADDRESS_PATTERN)

        const val MAX_REPEAT_SECONDS = 600
        val LONGEST_REPEAT: Duration = Duration.ofSeconds(MAX_REPEAT_SECONDS.toLong())
        const val ALL = 100

        /** As much as Minecraft lets somebody write at once. */
        const val MAX_LETTERS = 256
    }
}

/** Whoever is held back [hits] times [within] this time gets what the template gives them (D-0364). */
data class RulePunishment(
    val templateId: UUID,
    val hits: Int,
    val within: Duration,
) {
    init {
        require(hits in 1..MAX_HITS) { "A rule punishes after 1 to $MAX_HITS messages" }
        require(within.isPositive && within <= LONGEST) { "The time to count in is at most $MAX_MINUTES minutes" }
    }

    companion object {
        const val MAX_HITS = 100
        const val MAX_MINUTES = 1_440
        val LONGEST: Duration = Duration.ofMinutes(MAX_MINUTES.toLong())
    }
}
