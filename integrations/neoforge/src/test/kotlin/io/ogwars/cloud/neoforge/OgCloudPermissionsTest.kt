package io.ogwars.cloud.neoforge

import io.kotest.matchers.shouldBe
import net.neoforged.neoforge.server.permission.nodes.PermissionNode
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes
import org.junit.jupiter.api.Test
import java.util.UUID

class OgCloudPermissionsTest {
    private val steve = UUID.fromString("0192d2c1-1a2b-7c3d-8e4f-123456789abc")
    private val build = PermissionNode("shopmod", "build", PermissionTypes.BOOLEAN, { _, _, _ -> false })
    private val homes = PermissionNode("shopmod", "homes", PermissionTypes.INTEGER, { _, _, _ -> 3 })
    private val handler =
        OgCloudPermissions(listOf(build, homes)) { player, node ->
            player == steve &&
                node == build.nodeName
        }

    @Test
    fun `a rank's node grants a mod's boolean permission of that name`() {
        handler.getOfflinePermission(steve, build) shouldBe true
    }

    @Test
    fun `anything a rank does not grant keeps NeoForge's own answer`() {
        handler.getOfflinePermission(UUID.randomUUID(), build) shouldBe false
        handler.getOfflinePermission(steve, homes) shouldBe 3
    }

    @Test
    fun `it is the handler the catalog's overlay selects`() {
        handler.identifier.toString() shouldBe "ogcloud:ranks"
        handler.registeredNodes shouldBe setOf(build, homes)
    }
}
