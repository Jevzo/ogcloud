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
        now: Instant,
    ): List<ChatLine> {
        val wroteOn = members(ValkeyKeys.chatServers(playerUuid), now).map { it.utf8().storedUuid() }
        return (wroteOn + listOfNotNull(current)).distinct().flatMap { lines(ValkeyKeys.chat(it), now) }.inOrder()
    }

    override fun between(
        first: String,
        second: String,
        now: Instant,
    ): List<ChatLine> = lines(privateKey(first, second), now).inOrder()

    override fun partners(
        playerName: String,
        now: Instant,
    ): List<String> = members(ValkeyKeys.chatPartners(playerName), now).map { it.utf8() }

    private fun List<ChatLine>.inOrder() = sortedWith(compareBy({ it.saidAt }, { it.id }))

    private fun lines(
        key: String,
        now: Instant,
    ): List<ChatLine> = members(key, now).mapNotNull { log.skipUnreadable(key) { RecordCodec.decodeChatLine(key, it) } }

    // Where nobody writes any more, nothing trims the set, but what is too old is forgotten all the same.
    private fun members(
        key: String,
        now: Instant,
    ): List<ByteArray> {
        val from = now.minus(ValkeyKeys.CHAT_TTL).toEpochMilli()
        return valkey.sync().zrange(key, ZRange.byScore(Range.create(from, Long.MAX_VALUE)))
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
