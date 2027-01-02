package io.ogwars.cloud.node.core.sdk

import io.ogwars.cloud.contracts.ModerationLimits
import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_MUTE
import io.ogwars.cloud.contracts.node.v1.AdminRequestResult
import io.ogwars.cloud.contracts.node.v1.ChatRule
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.node.v1.RepeatCheck
import io.ogwars.cloud.contracts.node.v1.Welcome
import io.ogwars.cloud.contracts.node.v1.WordCheck
import io.ogwars.cloud.node.core.moderation.punishment
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.runtime.FakeServerPlatform
import io.ogwars.cloud.node.core.runtime.FakeSession
import io.ogwars.cloud.node.core.runtime.ManualScheduler
import io.ogwars.cloud.node.core.runtime.NodeIdentity
import io.ogwars.cloud.node.core.runtime.OnlinePlayer
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.sdk.GroupType
import io.ogwars.cloud.sdk.OgCloudException
import io.ogwars.cloud.text.toPlain
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/** What plugins ask the moderation for (D-0364), on a game server. */
class ModerationTest {
    private val platform = FakeServerPlatform()
    private val queries = FakeQueries()
    private val messages = Messages.load()
    private lateinit var session: FakeSession
    private val runtime =
        ServerRuntime(
            NodeIdentity("s-1", "bedwars", GroupType.DYNAMIC, 50),
            platform,
            queries,
            messages,
            StoredTexts(),
            ManualScheduler().executor,
            Runnable::run,
            mockk(),
        ) { listener -> FakeSession(listener).also { session = it } }
    private val moderation = runtime.api.moderation
    private val steve = UUID.randomUUID().also { platform.players += OnlinePlayer(it, "Steve", "s-1") }

    @Test
    fun `whether a player here is muted is known at once, and asked for while it is not`() {
        queries.permissionGroups["default"] = PermissionGroup.newBuilder().setPermissionGroupId("default").build()
        queries.profiles[steve] = profile(muted = true)
        moderation.isMuted(steve).join() shouldBe true

        runtime.joined(steve).join()
        queries.profiles.remove(steve)
        moderation.isMuted(steve).getNow(false) shouldBe true
    }

    @Test
    fun `a mute that is over is none`() {
        queries.profiles[steve] = profile(muted = true, since = Instant.now().minus(Duration.ofHours(2)))
        moderation.isMuted(steve).join() shouldBe false
        queries.profiles[steve] = profile(muted = false)
        moderation.isMuted(steve).join() shouldBe false
    }

    @Test
    fun `nobody is called free to write whom OgCloud has forgotten`() {
        refusal(moderation.isMuted(steve)) shouldBe messages.text(Message.ERROR_PLAYER_OFFLINE).toPlain()
    }

    @Test
    fun `what a player writes in a plugin's chat is held back like chat, and they read why`() {
        queries.chatRules +=
            ChatRule
                .newBuilder()
                .setRuleId("r-1")
                .setPunishes(true)
                .setWords(WordCheck.newBuilder().addWords("idiot"))
                .build()
        queries.chatRules += ChatRule.newBuilder().setRepeats(RepeatCheck.newBuilder().setSeconds(30)).build()
        session.listener.welcomed(Welcome.getDefaultInstance())

        moderation.mayWrite(steve, "Hello", "Alex").join() shouldBe true
        moderation.mayWrite(steve, "Hello", "Rita").join() shouldBe true
        platform.messages.size shouldBe 0
        moderation.mayWrite(steve, "Hello", "Alex").join() shouldBe false
        moderation.mayWrite(steve, "you idiot", "Alex").join() shouldBe false
        platform.messages.map { it.first } shouldBe listOf(steve, steve)
        session.sent
            .single { it.hasHeldMessage() }
            .heldMessage.text shouldBe "you idiot"
    }

    @Test
    fun `a muted player writes in no plugin's chat either`() {
        queries.permissionGroups["default"] = PermissionGroup.newBuilder().setPermissionGroupId("default").build()
        queries.profiles[steve] = profile(muted = true)
        runtime.joined(steve).join()

        moderation.mayWrite(steve, "Hello", "Alex").join() shouldBe false
        platform.messages.single().first shouldBe steve
    }

    @Test
    fun `punishments and reports go out in the plugin's own name`() {
        moderation.punish(steve, "Killaura").join()
        moderation.report(steve, " 14 hits in 2 s ").join()

        session.adminRequests.map { it.actingPlayerUuid } shouldContainExactly listOf("", "")
        session.adminRequests.map { it.plugin.playerUuid }.distinct() shouldBe listOf(steve.toString())
        session.adminRequests.map { it.plugin.punishTemplate to it.plugin.reportReason } shouldContainExactly
            listOf("Killaura" to "", "" to "14 hits in 2 s")
    }

    @Test
    fun `nobody else's players, and a refusal in plain words`() {
        val elsewhere = UUID.randomUUID()
        listOf(
            moderation.isMuted(elsewhere),
            moderation.mayWrite(elsewhere, "Hello", ""),
            moderation.punish(elsewhere, "Killaura"),
            moderation.report(elsewhere, "Killaura"),
        ).forEach { refusal(it) shouldBe messages.text(Message.ERROR_NOT_OWN_SERVER).toPlain() }
        session.adminRequests.size shouldBe 0

        session.adminResult = AdminRequestResult.newBuilder().setError(NodeErrors.PLAYER_PROTECTED).build()
        refusal(moderation.punish(steve, "Killaura")) shouldBe messages.text(Message.ERROR_PLAYER_PROTECTED).toPlain()
    }

    @Test
    fun `a reason is one line of some length that everybody can read`() {
        val hidden = listOf("\u200B", "\u202Earuallik", "§cKillaura", "a\u2028b")
        (hidden + listOf(" ", "a\nb", "x".repeat(ModerationLimits.MAX_PLUGIN_REASON + 1))).forEach {
            shouldThrow<IllegalArgumentException> { moderation.report(steve, it) }
        }
        shouldThrow<IllegalArgumentException> { moderation.punish(steve, " ") }
        session.adminRequests.size shouldBe 0
    }

    private fun refusal(answer: CompletableFuture<*>) =
        shouldThrow<CompletionException> { answer.join() }.cause.shouldBeInstanceOf<OgCloudException>().message

    private fun profile(
        muted: Boolean,
        since: Instant = Instant.now(),
    ): PlayerProfile =
        PlayerProfile
            .newBuilder()
            .setPlayerName("Steve")
            .setPermissionGroupId("default")
            .apply { if (muted) setMute(punishment(PUNISHMENT_KIND_MUTE, since, Duration.ofHours(1))) }
            .build()
}
