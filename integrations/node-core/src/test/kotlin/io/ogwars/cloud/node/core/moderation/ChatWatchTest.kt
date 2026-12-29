package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_MUTE
import io.ogwars.cloud.contracts.node.v1.ChatLines
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.toInstant
import io.ogwars.cloud.node.core.MutableClock
import io.ogwars.cloud.node.core.permission.PermissionCache
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.time.Instant
import java.util.UUID

class ChatWatchTest {
    private val clock = MutableClock(Instant.parse("2026-12-28T17:00:00Z"))
    private val queries = FakeQueries()
    private val permissions = PermissionCache(queries, clock)
    private val network = NetworkState().apply { update(settings(1, keepsChat = true)) }
    private val texts = PunishmentTexts(Messages.load(), StoredTexts(), network, clock)
    private val sent = mutableListOf<ChatLines>()
    private var connected = true
    private val watch =
        ChatWatch(MuteGuard(permissions, network, texts, clock), network, clock) { connected && sent.add(it) }
    private val steve = OnlinePlayer(UUID.randomUUID(), "Steve", "l-1")
    private val muted = OnlinePlayer(UUID.randomUUID(), "Alex", "l-1")

    init {
        queries.permissionGroups["default"] = PermissionGroup.newBuilder().setPermissionGroupId("default").build()
        val profile = PlayerProfile.newBuilder().setPlayerName("Alex").setPermissionGroupId("default")
        val mute = punishment(PUNISHMENT_KIND_MUTE, clock.now, Duration.ofHours(1))
        permissions.load(muted.uuid, profile.setMute(mute).build())
    }

    private fun settings(
        version: Long,
        keepsChat: Boolean,
    ) = moderationSettings(version).toBuilder().setKeepsChat(keepsChat).build()

    private fun written() = sent.flatMap { it.linesList }.map { it.said }

    @Test
    fun `what was written goes out once, with who, where and when`() {
        watch.said(steve, " Hello ")
        clock.advance(Duration.ofSeconds(1))
        watch.said(steve.copy(serverId = "b-1"), "x".repeat(300))
        watch.flush()
        watch.flush()

        val (first, second) = sent.single().linesList
        first.serverId shouldBe "l-1"
        first.said.playerUuid shouldBe steve.uuid.toString()
        first.said.playerName shouldBe "Steve"
        first.said.text shouldBe "Hello"
        second.serverId shouldBe "b-1"
        second.said.text shouldBe "x".repeat(256)
        second.said.saidAt.toInstant() shouldBe clock.now
    }

    @ParameterizedTest
    @CsvSource(
        "/msg Alex you noob,        Alex, false, you noob",
        "/msg \"Alex\" you noob,      Alex, false, you noob",
        "minecraft:tell .Bedrock hi, .Bedrock, false, hi",
        "/R you  noob,              '',   true,  you  noob",
        "/me waves,                 '',   false, /me waves",
        "/tm push now,              '',   false, /tm push now",
    )
    fun `commands for talking say whom they went to`(
        command: String,
        recipient: String,
        reply: Boolean,
        text: String,
    ) {
        watch.ran(steve, command)
        watch.flush()

        val said = written().single()
        Triple(said.recipientName, said.reply, said.text) shouldBe Triple(recipient, reply, text)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "\"", "'"])
    fun `a private message to a player's id says to which`(quote: String) {
        watch.ran(steve, "/msg $quote${muted.uuid}$quote you noob")
        watch.flush()

        val said = written().single()
        Triple(said.recipientUuid, said.recipientName, said.text) shouldBe Triple("${muted.uuid}", "", "you noob")
    }

    @ParameterizedTest
    @ValueSource(strings = ["/login secret", "/msg Alex", "/msg", "/msg @a hi", "/r", "/me", "/hub", "/", ""])
    fun `no other command is read, nor one that says nothing`(command: String) {
        watch.ran(steve, command)
        watch.flush()

        sent shouldBe emptyList()
    }

    @Test
    fun `nothing is read of muted players, between two servers or while nobody can be reported`() {
        watch.said(muted, "Let me out")
        watch.ran(muted, "/msg Steve let me out")
        watch.said(steve.copy(serverId = null), "Anybody here?")
        network.update(settings(2, keepsChat = false))
        watch.said(steve, "Not read")
        watch.flush()

        sent shouldBe emptyList()
    }

    @Test
    fun `what nobody took waits a minute, the newest lines of a crowd`() {
        connected = false
        watch.said(steve, "Too long ago")
        clock.advance(Duration.ofSeconds(50))
        repeat(600) { watch.said(steve, "Line $it") }
        watch.flush()
        clock.advance(Duration.ofSeconds(20))
        connected = true
        watch.said(steve, "Back again")

        written().map { it.text }.first() shouldBe "Line 101"
        written().map { it.text }.last() shouldBe "Back again"
        clock.advance(Duration.ofSeconds(1))
        watch.flush()
        sent.size shouldBe 1

        connected = false
        watch.said(steve, "Never told")
        clock.advance(Duration.ofSeconds(61))
        connected = true
        watch.flush()
        sent.size shouldBe 1
    }

    @Test
    fun `a crowd's chat goes out in messages of a fixed size`() {
        repeat(1_100) { watch.said(steve, "Line $it") }
        watch.flush()

        sent.map { it.linesCount } shouldContainExactly listOf(500, 500, 100)
        written().map { it.text } shouldContainExactly List(1_100) { "Line $it" }
    }
}
