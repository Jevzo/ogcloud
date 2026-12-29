package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.node.v1.ChatRule
import io.ogwars.cloud.contracts.node.v1.HeldMessage
import io.ogwars.cloud.node.core.query.KeptList
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.text.ChatFilter
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.Written
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The network's chat rules, as a server holds what its players write against them (D-0366). Every rule judges by itself:
 * the writer reads what the first one says, and the platform hears of each that punishes. Safe on any thread.
 */
class ChatRules(
    queries: NodeQueries,
    private val messages: Messages,
    private val nanoTime: () -> Long,
    private val tell: (HeldMessage) -> Unit,
) {
    private class Rule(
        val id: String,
        val punishes: Boolean,
        val check: Check,
    )

    private sealed interface Check {
        /** Judges a text by itself; [onlyTalk] leaves out what stands on signs, in books and the like. */
        class Text(
            val filter: ChatFilter,
            val onlyTalk: Boolean,
            val refusal: (ChatFilter.Found) -> RichText,
        ) : Check

        class Repeats(
            val within: Duration,
        ) : Check
    }

    /** What a player wrote lately on this server. */
    private inner class Memory {
        /** What they said last, newest at the end. */
        val said = ArrayDeque<Pair<String, Long>>()

        /** What the platform heard of already, and when, by rule and text. */
        val told = HashMap<Pair<String, String>, Long>()

        /** Books and the like are judged on the server's own thread, and a client may send one after the other. */
        val written = Allowance(most = 2 * LONGEST_BOOK, perSecond = LONGEST_BOOK / 10, nanoTime)

        /** The gateway passes on no more either, and the session is there for others too. */
        val telling = Allowance(most = 20, perSecond = 2, nanoTime)
    }

    private val kept = KeptList("the chat rules", queries::chatRules) { list -> rules = list.mapNotNull(::prepared) }
    private val memories = ConcurrentHashMap<UUID, Memory>()
    private val log = System.getLogger(ChatRules::class.java.name)

    @Volatile
    private var rules = emptyList<Rule>()

    /** For every change of them and every Welcome. */
    fun refresh() = kept.refresh()

    /**
     * Every now and then: without rules everything passes, so a failed load is not left until the next change. A message
     * of a player who left may be judged after [forget], so whoever is not [here] is forgotten once more.
     */
    fun upkeep(here: Set<UUID>) {
        kept.retry()
        memories.keys.retainAll(here)
    }

    fun forget(player: UUID) {
        memories.remove(player)
    }

    /**
     * What [player] reads in place of what they said; null lets it pass. The same words to somebody else, as [to] tells
     * them apart, are no repetition; it is null when nobody knows who reads them.
     */
    fun said(
        player: UUID,
        text: String,
        to: String? = "",
    ): RichText? {
        if (rules.isEmpty() || text.isBlank()) return null
        val written = Written(text)
        val gist = to?.let { ChatFilter.gist(written)?.let { said -> "$to $said" } }
        val memory = memories.computeIfAbsent(player) { Memory() }
        return synchronized(memory) {
            val refused = held(player, text, memory) { check -> refusal(check, written, gist, memory) }
            if (refused == null && gist != null) memory.remember(gist)
            refused
        }
    }

    /** The same for what they write elsewhere, each of [parts] by itself, such as the pages of a book. */
    fun wrote(
        player: UUID,
        parts: List<String>,
    ): RichText? {
        if (rules.isEmpty()) return null
        val memory = memories.computeIfAbsent(player) { Memory() }
        return synchronized(memory) {
            if (!memory.written.take(parts.sumOf(String::length))) {
                messages.text(Message.HELD_TOO_MUCH)
            } else {
                // Every part is judged, since a later one may be what a rule punishes for.
                parts.filter(String::isNotBlank).mapNotNull { judged(player, it, memory) }.firstOrNull()
            }
        }
    }

    private fun judged(
        player: UUID,
        part: String,
        memory: Memory,
    ): RichText? {
        val written = Written(part)
        return held(player, part, memory, again = false) { check ->
            (check as? Check.Text)?.takeUnless { it.onlyTalk }?.let { it.filter.find(written)?.let(it.refusal) }
        }
    }

    private fun refusal(
        check: Check,
        text: Written,
        gist: String?,
        memory: Memory,
    ): RichText? =
        when (check) {
            is Check.Text -> {
                check.filter.find(text)?.let(check.refusal)
            }

            is Check.Repeats -> {
                messages.text(Message.HELD_REPEAT).takeIf {
                    memory.said.any { (said, at) -> said == gist && nanoTime() - at < check.within.toNanos() }
                }
            }
        }

    /** Unless it counts [again], the platform hears of the same text only once in a while: an anvil asks at every click. */
    private fun held(
        player: UUID,
        text: String,
        memory: Memory,
        again: Boolean = true,
        judge: (Check) -> RichText?,
    ): RichText? {
        val refusals = rules.mapNotNull { rule -> judge(rule.check)?.let { rule to it } }
        refusals
            .map { it.first }
            .filter { it.punishes && (again || !memory.toldLately(it.id, text)) && memory.telling.take(1) }
            .forEach { tell(heldMessage(player, it.id, text)) }
        return refusals.firstOrNull()?.second
    }

    private fun Memory.toldLately(
        rule: String,
        text: String,
    ): Boolean {
        val now = nanoTime()
        told.values.removeIf { now - it >= TOLD_FOR.toNanos() }
        return told.putIfAbsent(rule to text, now) != null
    }

    private fun Memory.remember(gist: String) {
        said.addLast(gist to nanoTime())
        if (said.size > MOST_REMEMBERED) said.removeFirst()
    }

    private fun heldMessage(
        player: UUID,
        rule: String,
        text: String,
    ): HeldMessage {
        val plain = text.map { if (it.isISOControl()) ' ' else it }.joinToString("")
        return HeldMessage
            .newBuilder()
            .setRuleId(rule)
            .setPlayerUuid(player.toString())
            .setText(plain.take(ChatFilter.MAX_TEXT))
            .build()
    }

    /** Null for one that this release cannot judge by, which the others do not suffer from. */
    private fun prepared(rule: ChatRule): Rule? =
        try {
            checkOf(rule)?.let { Rule(rule.ruleId, rule.punishes, it) }
        } catch (e: IllegalArgumentException) {
            log.log(System.Logger.Level.WARNING, "Leaving out the chat rule ${rule.ruleId}", e)
            null
        }

    private fun checkOf(rule: ChatRule): Check? =
        when (rule.checkCase) {
            ChatRule.CheckCase.WORDS -> {
                Check.Text(ChatFilter.Words(rule.words.wordsList), onlyTalk = false) {
                    messages.text(Message.HELD_WORD, "word" to it.part.orEmpty())
                }
            }

            ChatRule.CheckCase.LINKS -> {
                Check.Text(ChatFilter.Links(rule.links.allowedList), onlyTalk = false) {
                    messages.text(Message.HELD_LINK, "address" to it.part.orEmpty())
                }
            }

            ChatRule.CheckCase.REPEATS -> {
                Check.Repeats(Duration.ofSeconds(rule.repeats.seconds.toLong()))
            }

            ChatRule.CheckCase.CAPITALS -> {
                Check.Text(ChatFilter.Capitals(rule.capitals.percent, rule.capitals.letters), onlyTalk = true) {
                    messages.text(Message.HELD_CAPITALS)
                }
            }

            ChatRule.CheckCase.CHECK_NOT_SET, null -> {
                null
            }
        }

    private companion object {
        /** Whoever writes other things in between has not said the same again and again. */
        const val MOST_REMEMBERED = 10

        /** A hundred pages. */
        const val LONGEST_BOOK = 100 * ChatFilter.MAX_TEXT
        val TOLD_FOR: Duration = Duration.ofSeconds(10)
    }
}
