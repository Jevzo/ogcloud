package io.ogwars.cloud.livestate

import io.ogwars.cloud.contracts.node.v1.CustomPunishment
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.domain.punishment.Lift
import io.ogwars.cloud.domain.punishment.MODERATOR
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.punishment.punishment
import io.ogwars.cloud.domain.punishment.punishmentTemplate
import io.ogwars.cloud.domain.server.T0
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.time.Duration
import com.google.protobuf.Duration as ProtoDuration
import io.ogwars.cloud.contracts.events.v1.PunishmentKind as ProtoPunishmentKind

class PunishmentMessagesTest {
    @Test
    fun `a punishment says until when it lasts, and nothing when it never ends`() {
        val ends = punishment(endsAt = T0.plusSeconds(60), message = "<red>{reason}").toProto()
        val never = punishment(lift = Lift(T0.plusSeconds(5), MODERATOR)).toProto()

        ends.number shouldBe 1042
        ends.message shouldBe "<red>{reason}"
        ends.moderator shouldBe "Alex"
        ends.step shouldBe 2
        ends.endsAt shouldBe T0.plusSeconds(60).toTimestamp()
        ends.hasLiftedAt() shouldBe false
        never.hasEndsAt() shouldBe false
        never.message shouldBe ""
        never.liftedAt shouldBe T0.plusSeconds(5).toTimestamp()
    }

    @Test
    fun `whoever was erased is not named`() {
        val byNobody = punishment().copy(issuedBy = MODERATOR.copy(name = null), template = null).toProto()

        byNobody.moderator shouldBe ""
        byNobody.step shouldBe 0
    }

    @Test
    fun `a template's last step may have no end`() {
        val steps = punishmentTemplate().toProto().stepsList

        steps.map { it.hasDuration() } shouldBe listOf(true, true, false)
        steps[1].duration.seconds shouldBe Duration.ofDays(1).toSeconds()
    }

    @ParameterizedTest
    @EnumSource(PunishmentKind::class)
    fun `every kind survives the round trip`(kind: PunishmentKind) {
        order(kind.toProto(), "Rude").toDomain() shouldBe Sentence(kind, "Rude", null)
    }

    @Test
    fun `an order nobody could carry out is refused`() {
        val mute = ProtoPunishmentKind.PUNISHMENT_KIND_MUTE

        order(mute, "Rude", seconds = 90).toDomain().duration shouldBe Duration.ofSeconds(90)
        shouldThrow<IllegalArgumentException> { order(mute, "Rude", seconds = 0).toDomain() }
        shouldThrow<IllegalArgumentException> { order(mute, "").toDomain() }
        shouldThrow<IllegalArgumentException> {
            order(ProtoPunishmentKind.PUNISHMENT_KIND_KICK, "Rude", seconds = 90).toDomain()
        }
        shouldThrow<IllegalArgumentException> {
            order(ProtoPunishmentKind.PUNISHMENT_KIND_UNSPECIFIED, "Rude").toDomain()
        }
    }

    private fun order(
        kind: ProtoPunishmentKind,
        reason: String,
        seconds: Long? = null,
    ): CustomPunishment =
        CustomPunishment
            .newBuilder()
            .setKind(kind)
            .setReason(reason)
            .apply { seconds?.let { setDuration(ProtoDuration.newBuilder().setSeconds(it)) } }
            .build()
}
