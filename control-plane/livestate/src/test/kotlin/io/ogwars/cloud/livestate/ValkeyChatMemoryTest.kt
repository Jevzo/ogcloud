package io.ogwars.cloud.livestate

import io.ogwars.cloud.domain.moderation.ChatLine
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class ValkeyChatMemoryTest : ValkeyTest() {
    private val chat = ValkeyChatMemory(valkey)
    private val lobby = UUID.randomUUID()
    private val bedwars = UUID.randomUUID()
    private val steve = UUID.randomUUID()
    private val rita = UUID.randomUUID()

    @Test
    fun `the servers a player wrote on come back whole, the oldest line first`() {
        val hello = line(rita, "Rita", "Hello", secondsAgo = 60)
        val insult = line(steve, "Steve", "You noob", secondsAgo = 30)
        val later = line(steve, "Steve", "Good game", secondsAgo = 10)
        chat.remember(lobby, listOf(insult, hello), NOW)
        chat.remember(bedwars, listOf(later), NOW)
        // Somebody delivered it twice.
        chat.remember(bedwars, listOf(later), NOW)

        chat.aroundPlayer(steve, current = null, NOW) shouldContainExactly listOf(hello, insult, later)
        chat.aroundPlayer(rita, current = null, NOW) shouldContainExactly listOf(hello, insult)
        chat.aroundPlayer(rita, current = bedwars, NOW) shouldContainExactly listOf(hello, insult, later)
        chat.aroundPlayer(UUID.randomUUID(), current = lobby, NOW) shouldContainExactly listOf(hello, insult)
    }

    @Test
    fun `nothing written after the time asked for comes back, nor a server they only wrote on since`() {
        val before = line(steve, "Steve", "You noob", secondsAgo = 30)
        val after = line(steve, "Steve", "Good game", secondsAgo = 10)
        chat.remember(lobby, listOf(before, after), NOW)
        val elsewhere = line(rita, "Rita", "Hello", secondsAgo = 40)
        chat.remember(bedwars, listOf(elsewhere, line(steve, "Steve", "Hi", secondsAgo = 5)), NOW)
        val whisper = line(steve, "Steve", "Psst", secondsAgo = 5, to = "Rita")
        chat.remember(lobby, listOf(whisper), NOW)
        val reported = NOW.minusSeconds(20)

        chat.aroundPlayer(steve, current = null, reported) shouldContainExactly listOf(before)
        chat.aroundPlayer(steve, current = bedwars, reported) shouldContainExactly listOf(elsewhere, before)
        chat.between("Steve", "Rita", reported).shouldBeEmpty()
    }

    @Test
    fun `private messages are only between the two, whoever wrote them`() {
        val asked = line(steve, "Steve", "Want free coins?", secondsAgo = 20, to = "rita")
        val answered = line(rita, "Rita", "No", secondsAgo = 10, to = "Steve")
        val other = line(steve, "Steve", "Free coins?", secondsAgo = 5, to = "Alex")
        chat.remember(lobby, listOf(asked, answered, other), NOW)

        chat.between("Rita", "Steve", NOW) shouldContainExactly listOf(asked, answered)
        chat.between("STEVE", "alex", NOW) shouldContainExactly listOf(other)
        chat.aroundPlayer(steve, current = lobby, NOW).shouldBeEmpty()
        chat.partners("Steve", NOW) shouldContainExactlyInAnyOrder listOf("rita", "alex")
        chat.partners("RITA", NOW) shouldContainExactly listOf("steve")
        chat.partners("Steve", NOW.plusSeconds(16 * 60)).shouldBeEmpty()
    }

    @Test
    fun `chat is forgotten after 15 minutes, on quiet servers too`() {
        val old = line(steve, "Steve", "Long ago", secondsAgo = 16 * 60)
        val recent = line(steve, "Steve", "Now", secondsAgo = 0)
        chat.remember(lobby, listOf(old, recent), NOW)

        chat.aroundPlayer(steve, null, NOW) shouldContainExactly listOf(recent)
        chat.aroundPlayer(steve, lobby, NOW.plusSeconds(15 * 60 + 1)).shouldBeEmpty()
        val kept = ValkeyKeys.CHAT_TTL.toMillis()
        valkey.sync().pttl(ValkeyKeys.chat(lobby)) shouldBeInRange kept - 60_000..kept
    }

    @Test
    fun `a flood pushes out its own oldest lines`() {
        val flood = List(3_010) { line(steve, "Steve", "Spam $it", millisAgo = 10_000L - it) }
        flood.chunked(500).forEach { chat.remember(lobby, it, NOW) }

        val left = chat.aroundPlayer(steve, null, NOW)
        left shouldHaveSize 3_000
        left.first() shouldBe flood[10]
    }

    @Test
    fun `a line this version cannot read is left out`() {
        val readable = line(steve, "Steve", "Hi", secondsAgo = 1)
        chat.remember(lobby, listOf(readable), NOW)
        valkey.sync().zadd(ValkeyKeys.chat(lobby), NOW.toEpochMilli().toDouble(), byteArrayOf(-1, -1, -1))

        chat.aroundPlayer(steve, null, NOW) shouldContainExactly listOf(readable)
    }

    @Test
    fun `whoever used the dashboard is around for a while`() {
        val presence = ValkeyUserPresence(valkey)
        val user = UUID.randomUUID()
        presence.isAround(user) shouldBe false

        presence.seen(user)

        presence.isAround(user) shouldBe true
        val kept = ValkeyKeys.USER_SEEN_TTL.toMillis()
        valkey.sync().pttl(ValkeyKeys.userSeen(user)) shouldBeInRange kept - 60_000..kept
    }

    private fun line(
        player: UUID,
        name: String,
        text: String,
        secondsAgo: Long,
        to: String? = null,
    ) = line(player, name, text, NOW.minusSeconds(secondsAgo), to)

    private fun line(
        player: UUID,
        name: String,
        text: String,
        millisAgo: Long,
    ) = line(player, name, text, NOW.minusMillis(millisAgo), null)

    private fun line(
        player: UUID,
        name: String,
        text: String,
        at: Instant,
        to: String?,
    ) = ChatLine(UUID.randomUUID(), player, name, "lobby-1", to, text, at)
}
