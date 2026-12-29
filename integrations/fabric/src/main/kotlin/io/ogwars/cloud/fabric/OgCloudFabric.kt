package io.ogwars.cloud.fabric

import io.ogwars.cloud.vanilla.ModLoader
import io.ogwars.cloud.vanilla.VanillaCommand
import io.ogwars.cloud.vanilla.VanillaNode
import me.lucko.fabric.api.permissions.v0.PermissionCheckEvent
import me.lucko.fabric.api.permissions.v0.Permissions
import net.fabricmc.api.DedicatedServerModInitializer
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.util.TriState
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.permissions.PermissionLevel

/** OgCloud's Fabric mod: it starts the shared vanilla node and bridges Fabric's permission API (D-0262). */
class OgCloudFabric :
    DedicatedServerModInitializer,
    ModLoader {
    @Volatile
    private var node: VanillaNode? = null

    override val integrationVersion: String =
        FabricLoader
            .getInstance()
            .getModContainer(MOD_ID)
            .orElseThrow()
            .metadata.version.friendlyString

    override val asksForChat = false

    override fun onInitializeServer() {
        CommandRegistrationCallback.EVENT.register { dispatcher, _, _ -> VanillaCommand.register(dispatcher) { node } }
        // Before the server takes logins: until then the handshake mixin refuses them (D-0065).
        ServerLifecycleEvents.SERVER_STARTING.register { node = VanillaNode.startOrStop(it, this) }
        ServerLifecycleEvents.SERVER_STOPPING.register { node?.stopping() }
        ServerLifecycleEvents.SERVER_STOPPED.register {
            node?.close()
            node = null
        }
        // Other mods asking Fabric's permission API see OgCloud's ranks, as Bukkit plugins do.
        PermissionCheckEvent.EVENT.register { source, permission ->
            val player = source.player
            if (player != null && node?.grants(player.uuid, permission) == true) TriState.TRUE else TriState.DEFAULT
        }
    }

    override fun permitted(
        player: ServerPlayer,
        node: String,
    ): Boolean = Permissions.check(player, node, PermissionLevel.GAMEMASTERS)

    private companion object {
        const val MOD_ID = "ogcloud"
    }
}
