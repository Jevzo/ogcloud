package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.moderation.ChatLine
import io.ogwars.cloud.domain.store.ChatMemory
import io.lettuce.core.Range
import io.lettuce.core.ZRange
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.UUID

/** One sorted set by time per server, and one per pair of players for what they wrote in private. */
class ValkeyChatMemory(
    private val valkey: ValkeyConnection,
) : ChatMemory {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun remember(
        serverId: UUID,
        lines: Collection<ChatLine>,
        now: Instant,
    ) {
        val (public, private) = lines.partition { it.recipientName == null }
        if (public.isNotEmpty()) {
            add(ValkeyKeys.chat(serverId), now, public.map { it.saidAt to RecordCodec.encode(it) })
        }
        public.groupBy { it.playerUuid }.forEach { (player, theirs) ->
            val last = theirs.maxOf { it.saidAt }
            add(ValkeyKeys.chatServers(player), now, listOf(last to serverId.toString().utf8()))
        }
        private.groupBy { privateKey(it.playerName, it.recipientName.orEmpty()) }.forEach { (key, theirs) ->
            add(key, now, theirs.map { it.saidAt to RecordCodec.encode(it) })
        }
        private
            .flatMap { line ->
                val recipient = line.recipientName.orEmpty()
                listOf(line.playerName to recipient, recipient to line.playerName).map { it to line.saidAt }
            }.groupBy({ (pair, _) -> pair.first.lowercase() }) { (pair, at) -> at to pair.second.lowercase().utf8() }
            .forEach { (name, others) -> add(ValkeyKeys.chatPartners(name), now, others) }
    }

    private fun add(
        key: String,
        now: Instant,
        members: List<Pair<Instant, ByteArray>>,
    ) {
        val scored = members.flatMap { (at, member) -> listOf(at.toEpochMilli().toString().utf8(), member) }
        valkey.evalLong(
            LuaScripts.REMEMBER,
            listOf(key),
            now.toEpochMilli().toString().utf8(),
            ValkeyKeys.CHAT_TTL.millisArg(),
            MOST_LINES.toString().utf8(),
            *scored.toTypedArray(),
        )
    }

    override fun aroundPlayer(
        playerUuid: UUID,
        current: UUID?,
        until: Instant,
    ): List<ChatLine> {
        // Kept with the last time they wrote there, which may have been after that, or only then.
        val wroteOn = members(ValkeyKeys.chatServers(playerUuid), until, Long.MAX_VALUE).map { it.utf8().storedUuid() }
        return (wroteOn + listOfNotNull(current))
            .distinct()
            .map { it to lines(ValkeyKeys.chat(it), until) }
            .filter { (server, lines) -> server == current || lines.any { it.playerUuid == playerUuid } }
            .flatMap { (_, lines) -> lines }
            .inOrder()
    }

    override fun between(
        first: String,
        second: String,
        until: Instant,
    ): List<ChatLine> = lines(privateKey(first, second), until).inOrder()

    override fun partners(
        playerName: String,
        now: Instant,
    ): List<String> = members(ValkeyKeys.chatPartners(playerName), now).map { it.utf8() }

    private fun List<ChatLine>.inOrder() = sortedWith(compareBy({ it.saidAt }, { it.id }))

    private fun lines(
        key: String,
        until: Instant,
    ): List<ChatLine> =
        members(key, until).mapNotNull { log.skipUnreadable(key) { RecordCodec.decodeChatLine(key, it) } }

    // Where nobody writes any more, nothing trims the set, but what is too old is forgotten all the same.
    private fun members(
        key: String,
        until: Instant,
        last: Long = until.toEpochMilli(),
    ): List<ByteArray> {
        val from = until.minus(ValkeyKeys.CHAT_TTL).toEpochMilli()
        return valkey.sync().zrange(key, ZRange.byScore(Range.create(from, last)))
    }

    private fun privateKey(
        first: String,
        second: String,
    ): String {
        val (one, other) = listOf(first.lowercase(), second.lowercase()).sorted()
        return ValkeyKeys.privateChat(one, other)
    }

    private companion object {
        /** Whoever floods a server's chat fills no more than this; people write a few lines a minute each. */
        const val MOST_LINES = 3_000
    }
}
