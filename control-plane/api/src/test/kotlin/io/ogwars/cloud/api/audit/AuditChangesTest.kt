package io.ogwars.cloud.api.audit

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper

class AuditChangesTest {
    private val changes = AuditChanges(JsonMapper())

    @Test
    fun `each changed field is named by its path, with short values`() {
        val before = mapOf("name" to "Lobby", "motd" to "", "scaling" to mapOf("max" to 5, "min" to 1), "version" to 1)
        val after = mapOf("name" to "Lobby", "motd" to "Hi", "scaling" to mapOf("max" to 6, "min" to 1), "version" to 2)

        changes.between(before, after) shouldBe mapOf("motd" to "\"\" → Hi", "scaling.max" to "5 → 6")
    }

    @Test
    fun `lists say what came and went`() {
        val before = mapOf("scopes" to listOf("groups:read", "groups:write"))
        val after = mapOf("scopes" to listOf("groups:read", "servers:read"))

        changes.between(before, after) shouldBe mapOf("scopes" to "+servers:read, -groups:write")
    }

    @Test
    fun `what appears or goes is compared with nothing`() {
        changes.between(mapOf("skin" to null), mapOf("skin" to mapOf("id" to 1))) shouldBe
            mapOf("skin.id" to "nothing → 1")
    }

    @Test
    fun `long and personal values stay out`() {
        val before = mapOf("icon" to "x".repeat(200), "email" to "a@example.com")
        val after = mapOf("icon" to null, "email" to "b@example.com")

        changes.between(before, after, personal = setOf("email")) shouldBe
            mapOf("icon" to "changed", "email" to "changed")
    }
}
