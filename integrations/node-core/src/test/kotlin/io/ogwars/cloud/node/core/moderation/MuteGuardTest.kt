package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_MUTE
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.node.core.MutableClock
import io.ogwars.cloud.node.core.permission.PermissionCache
import io.ogwars.cloud.node.core.query.FakeQueries
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.text.toPlain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.time.Instant
import java.util.UUID
import io.ogwars.cloud.contracts.events.v1.Punishment as PunishmentMessage

class MuteGuardTest {
    private val clock = MutableClock(Instant.parse("2026-12-28T17:00:00Z"))
    private val queries = FakeQueries()
    private val permissions = PermissionCache(queries, clock)
    private val network = NetworkState().apply { update(moderationSettings(1)) }
    private val texts = PunishmentTexts(Messages.load(), StoredTexts(), network, clock)
    private val guard = MuteGuard(permissions, network, texts, clock)
    private val steve = UUID.randomUUID()
    private val alex = UUID.randomUUID()

    init {
        queries.permissionGroups["default"] = PermissionGroup.newBuilder().setPermissionGroupId("default").build()
        permissions.load(
            steve,
            profile("Steve").setMute(punishment(PUNISHMENT_KIND_MUTE, clock.now, Duration.ofHours(1))).build(),
        )
        permissions.load(alex, profile("Alex").build())
    }

    private fun profile(name: String) = PlayerProfile.newBuilder().setPlayerName(name).setPermissionGroupId("default")

    @Test
    fun `a muted player reads why and until when, everybody else writes`() {
        guard.refusal(steve)?.toPlain() shouldBe "Steve is muted for Spam until 28.12.2026 19:00, 1 hour left"
        guard.refusal(alex) shouldBe null
        guard.refusal(UUID.randomUUID()) shouldBe null
    }

    @Test
    fun `whoever has just come waits until the server knows them, but not for long`() {
        val unknown = UUID.randomUUID()
        permissions.load(unknown)

        guard.refusal(unknown)?.toPlain() shouldBe WAIT
        guard.refusal(unknown, "/spawn") shouldBe null
        clock.advance(Duration.ofSeconds(10))
        guard.refusal(unknown) shouldBe null
    }

    @Test
    fun `a muted player who came just now writes nothing either, and reads why once this server knows`() {
        val mute = PunishmentMessage.newBuilder().setKind(PUNISHMENT_KIND_MUTE)
        val rita = UUID.randomUUID()
        permissions.load(rita, profile("Rita").setMute(mute).setElsewhere(true).build())

        guard.refusal(rita)?.toPlain() shouldBe WAIT
        guard.isMuted(rita) shouldBe true
    }

    @Test
    fun `a mute runs out by itself`() {
        clock.advance(Duration.ofHours(1))

        guard.refusal(steve) shouldBe null
        guard.refusal(steve, "/msg Alex hi") shouldBe null
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "/msg Alex hi", "/TELL Alex hi", "w Alex hi", "/me waves", "/tm hi", "/ msg Alex hi",
            "/minecraft:msg Alex hi", "/helpop hi", "/plugin:helpop hi", "/chat:shout hi",
        ],
    )
    fun `commands for talking are refused, the owner's among them`(command: String) {
        (guard.refusal(steve, command) != null) shouldBe true
        guard.refusal(alex, command) shouldBe null
    }

    @ParameterizedTest
    @ValueSource(strings = ["/hub", "/message", "/shout hi", "/spawn msg", "/", ""])
    fun `other commands go on working`(command: String) {
        guard.refusal(steve, command) shouldBe null
    }

    private companion object {
        const val WAIT = "One moment, this server is still checking whether you can write."
    }
}
