package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_BAN
import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_KICK
import io.ogwars.cloud.contracts.events.v1.PunishmentKind.PUNISHMENT_KIND_MUTE
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.text.toLegacy
import io.ogwars.cloud.text.toPlain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class PunishmentTextsTest {
    private val now = Instant.parse("2026-12-28T17:00:00Z")
    private val week = Duration.ofDays(7)
    private val network = NetworkState()
    private val texts = PunishmentTexts(Messages.load(), StoredTexts(), network, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun `a ban reads in the network's words, time zone and way to write a date`() {
        network.update(moderationSettings(1))
        val ban = punishment(PUNISHMENT_KIND_BAN, now.minus(Duration.ofHours(1)), week)

        texts.of(ban, "Steve").toLegacy() shouldBe
            "§cSteve is banned for Spam until 04.01.2027 17:00, 6 days 23 hours left, #1042"
    }

    @Test
    fun `what never ends says so where its end would stand`() {
        network.update(moderationSettings(1))

        texts.of(punishment(PUNISHMENT_KIND_MUTE, now, null), "Steve").toPlain() shouldBe
            "Steve is muted for Spam until for ever, for ever left"
        texts.length(punishment(PUNISHMENT_KIND_MUTE, now, null)).toLegacy() shouldBe "§lfor ever"
    }

    @Test
    fun `a template's own text comes first, and values never add formatting`() {
        network.update(moderationSettings(1))
        val kick =
            punishment(PUNISHMENT_KIND_KICK, now, null) {
                setMessage("<gold>{moderator} says: {reason}")
                setReason("<red>{name}")
            }

        texts.of(kick, "Steve").toLegacy() shouldBe "§6Alex says: <red>{name}"
    }

    @Test
    fun `nobody is named once the moderator was erased`() {
        network.update(moderationSettings(1))
        val kick = punishment(PUNISHMENT_KIND_KICK, now, null) { clearModerator() }

        texts.of(kick, "Steve").toPlain() shouldBe "Steve was kicked for Spam by somebody"
    }

    @Test
    fun `before the network's texts are known the reason stands alone`() {
        val mute = punishment(PUNISHMENT_KIND_MUTE, now, null)

        texts.of(mute, "Steve").toPlain() shouldBe "Spam"
        texts.length(mute).toPlain() shouldBe "permanent"
        texts.date(now) shouldBe "2026-12-28 17:00"
    }

    @Test
    fun `it runs until its end, or until somebody lifts it`() {
        val mute = punishment(PUNISHMENT_KIND_MUTE, now, week)

        mute.runsAt(now) shouldBe true
        mute.runsAt(now.plus(week)) shouldBe false
        punishment(PUNISHMENT_KIND_MUTE, now, null).runsAt(now.plus(Duration.ofDays(9999))) shouldBe true
        punishment(PUNISHMENT_KIND_MUTE, now, week) { setLiftedAt(now.toTimestamp()) }.runsAt(now) shouldBe false
    }
}
