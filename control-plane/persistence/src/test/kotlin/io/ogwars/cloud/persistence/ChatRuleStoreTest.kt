package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.moderation.ChatCheck
import io.ogwars.cloud.domain.moderation.ChatRule
import io.ogwars.cloud.domain.moderation.RulePunishment
import io.ogwars.cloud.domain.punishment.punishmentTemplate
import io.ogwars.cloud.domain.store.ChatRuleStore
import io.ogwars.cloud.domain.store.NameTakenException
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.util.UUID

@PersistenceTest
class ChatRuleStoreTest(
    @Autowired private val rules: ChatRuleStore,
    @Autowired private val templates: PunishmentTemplateStore,
) {
    private val insults =
        ChatRule(UUID.randomUUID(), "Insults", enabled = true, ChatCheck.Words(listOf("idiot", "*dumb*")), null)

    @Test
    fun `a rule keeps what it looks for, whatever its kind`() {
        val checks =
            listOf(
                ChatCheck.Capitals(percent = 70, letters = 8),
                ChatCheck.Links(listOf("example.com")),
                ChatCheck.Links(emptyList()),
                ChatCheck.Repeats(Duration.ofSeconds(30)),
                insults.check,
            )
        val written =
            checks.mapIndexed {
                i,
                check,
                ->
                insults.copy(id = UUID.randomUUID(), name = "Rule $i", check = check)
            }
        written.forEach(rules::create)

        rules.findAll() shouldContainExactly written.map { Revisioned(it, 0) }
    }

    @Test
    fun `only whoever saw it as it is changes a rule`() {
        rules.create(insults)
        val off = insults.copy(enabled = false, name = "Swearing")

        rules.update(expectedVersion = 0, off)

        rules.find(insults.id) shouldBe Revisioned(off, 1)
        shouldThrow<StaleUpdateException> { rules.update(expectedVersion = 0, insults) }
        rules.delete(insults.id)
        rules.find(insults.id) shouldBe null
    }

    @Test
    fun `no two rules share a name, whatever its case`() {
        rules.create(insults)

        shouldThrow<NameTakenException> { rules.create(insults.copy(id = UUID.randomUUID(), name = "INSULTS")) }
    }

    @Test
    fun `a rule whose template is gone only holds back`() {
        val template = punishmentTemplate(id = UUID.randomUUID())
        templates.create(template)
        val punishing = insults.copy(punishment = RulePunishment(template.id, hits = 3, Duration.ofMinutes(10)))
        rules.create(punishing)
        rules.find(insults.id)?.value shouldBe punishing

        templates.delete(template.id)

        rules.find(insults.id)?.value shouldBe insults
    }
}
