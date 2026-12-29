package io.ogwars.cloud.domain.punishment

import io.ogwars.cloud.domain.network.moderationSettings
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.text.InvalidTextException
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.util.UUID

class PunishmentTest {
    private val now = T0
    private val spam = punishmentTemplate()

    @Test
    fun `each time a template takes the next step, and then its last one for good`() {
        val lengths = (0..4).map { spam.sentence(earlier = it) }

        lengths.map { it.duration } shouldBe listOf(Duration.ofHours(1), Duration.ofDays(1), null, null, null)
        lengths.map { it.template?.step } shouldBe listOf(1, 2, 3, 4, 5)
        lengths.first().reason shouldBe "Chat spam"
    }

    @Test
    fun `what somebody lifted, or another template gave, is not a step`() {
        val byIt = punishment(endsAt = now).copy(template = TemplateStep(spam.id, step = 1))
        val lifted = punishment(endsAt = null).copy(template = byIt.template, lift = Lift(now, MODERATOR))
        val byAnother = punishment(endsAt = null).copy(template = TemplateStep(UUID.randomUUID(), step = 1))

        spam.next(listOf(lifted, byAnother), now) shouldBe Choice(spam, spam.sentence(earlier = 0), running = false)
        spam.next(listOf(lifted, byIt), now) shouldBe Choice(spam, spam.sentence(earlier = 1), running = false)
        spam.next(listOf(byIt.copy(endsAt = null)), now).running shouldBe true
    }

    @Test
    fun `a kick has no length`() {
        val kick = spam.copy(kind = PunishmentKind.KICK, steps = emptyList())

        shouldNotThrowAny { kick.requireValid() }
        kick.sentence(earlier = 2).duration shouldBe null
        shouldThrow<IllegalArgumentException> { spam.copy(kind = PunishmentKind.KICK).requireValid() }
        shouldThrow<IllegalArgumentException> { Sentence(PunishmentKind.KICK, "Rude", Duration.ofDays(1)) }
    }

    @Test
    fun `what lasts no time is no punishment`() {
        shouldThrow<IllegalArgumentException> { spam.copy(steps = listOf(Duration.ZERO)).requireValid() }
        shouldThrow<IllegalArgumentException> { spam.copy(steps = emptyList()).requireValid() }
        shouldThrow<IllegalArgumentException> { Sentence(PunishmentKind.BAN, "Rude", Duration.ofDays(-1)) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", " Spam", "Spam ", "Sp\nam", "§cSpam"])
    fun `a template's name can be typed and read`(name: String) {
        shouldThrow<IllegalArgumentException> { spam.copy(name = name).requireValid() }
    }

    @Test
    fun `a template's text is checked like every other`() {
        shouldNotThrowAny { spam.copy(message = "<red>{name}: {reason} until {until}").requireValid() }
        shouldThrow<InvalidTextException> { spam.copy(message = "<red>{server}").requireValid() }
        shouldThrow<IllegalArgumentException> { spam.copy(message = " ").requireValid() }
        // Nothing ends with a kick.
        shouldThrow<InvalidTextException> {
            spam.copy(kind = PunishmentKind.KICK, steps = emptyList(), message = "{until}").requireValid()
        }
    }

    @Test
    fun `the punishment that ends last is the one that counts`() {
        val short = punishment(endsAt = now.plusSeconds(60))
        val long = punishment(endsAt = now.plusSeconds(600))
        val forGood = punishment(endsAt = null)
        val lifted = forGood.copy(lift = Lift(now, MODERATOR))
        val over = punishment(endsAt = now)

        listOf(long, short, over, lifted).inForce(PunishmentKind.MUTE, now) shouldBe long
        listOf(long, forGood, short).inForce(PunishmentKind.MUTE, now) shouldBe forGood
        listOf(over, lifted).inForce(PunishmentKind.MUTE, now) shouldBe null
        listOf(long).inForce(PunishmentKind.BAN, now) shouldBe null
    }

    @Test
    fun `a kick never runs`() {
        punishment(PunishmentKind.KICK).isRunning(now) shouldBe false
    }

    @Test
    fun `the settings refuse what nobody could read or type`() {
        shouldNotThrowAny {
            moderationSettings(
                mutedCommands = listOf("r", "minecraft:say", "party.chat"),
            ).requireValid()
        }
        shouldThrow<IllegalArgumentException> { moderationSettings(banMessage = "").requireValid() }
        shouldThrow<InvalidTextException> { moderationSettings(kickMessage = "{left}").requireValid() }
        shouldThrow<IllegalArgumentException> { moderationSettings(mutedCommands = listOf("/r")).requireValid() }
        shouldThrow<IllegalArgumentException> { moderationSettings(mutedCommands = listOf("R")).requireValid() }
        listOf(emptyList(), listOf("x".repeat(70))).forEach {
            shouldNotThrowAny { moderationSettings(reportReasons = it).requireValid() }
        }
        val tooLong = listOf("x".repeat(71))
        listOf(listOf(" "), listOf("Spam "), listOf("Spam", "SPAM"), tooLong, List(31) { "Reason $it" }).forEach {
            shouldThrow<IllegalArgumentException> { moderationSettings(reportReasons = it).requireValid() }
        }
    }
}
