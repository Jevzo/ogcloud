package io.ogwars.cloud.domain.permission

import io.ogwars.cloud.domain.server.T0
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

class PermissionsTest {
    private val player = UUID.fromString("00000000-0000-0000-0000-000000000001")

    @Test
    fun `groups grant their nodes, and are saved only with nodes that can match`() {
        val mod = group(mapOf("ogcloud.admin.*" to "Manage servers"))

        mod.grants("ogcloud.admin.server") shouldBe true
        mod.grants("ogcloud.notify") shouldBe false
        mod.requireValid()
        shouldThrow<IllegalArgumentException> { group(mapOf("ogcloud*" to "")).requireValid() }
    }

    @Test
    fun `timed ranks expire`() {
        val rank = PlayerRank.assign(player, "vip", Duration.ofDays(30), T0)

        rank.expiresAt shouldBe T0.plus(Duration.ofDays(30))
        rank.isExpired(T0.plus(Duration.ofDays(29))) shouldBe false
        rank.isExpired(T0.plus(Duration.ofDays(30))) shouldBe true
    }

    @Test
    fun `permanent ranks never expire`() {
        val rank = PlayerRank.assign(player, "admin", null, T0)

        rank.expiresAt shouldBe null
        rank.isExpired(T0.plus(Duration.ofDays(10_000))) shouldBe false
    }

    private fun group(permissions: Map<String, String>) =
        PermissionGroup(
            "mod",
            "Moderator",
            weight = 50,
            permissions = permissions,
            display = RankDisplay(),
            isDefault = false,
        )
}
