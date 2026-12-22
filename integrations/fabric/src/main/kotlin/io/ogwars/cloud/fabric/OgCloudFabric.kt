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
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.permissions.PermissionLevel
import org.slf4j.LoggerFactory

/** OgCloud's Fabric mod: it starts the shared vanilla node and bridges Fabric's permission API (D-0262). */
class OgCloudFabric :
    DedicatedServerModInitializer,
    ModLoader {
    private val log = LoggerFactory.getLogger("OgCloud")

    @Volatile
    private var node: VanillaNode? = null

    override val integrationVersion: String =
        FabricLoader
            .getInstance()
            .getModContainer(MOD_ID)
            .orElseThrow()
            .metadata.version.friendlyString

    override fun onInitializeServer() {
        CommandRegistrationCallback.EVENT.register { dispatcher, _, _ -> VanillaCommand.register(dispatcher) { node } }
        // Before the server takes logins: until then the handshake mixin refuses them (D-0065).
        ServerLifecycleEvents.SERVER_STARTING.register { node = startOrStop(it) }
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

    override fun warn(
        message: String,
        error: Throwable?,
    ) = log.warn(message, error)

    /** Without OgCloud the server would take any forwarded login unchecked, so it stops instead (D-0065). */
    private fun startOrStop(server: MinecraftServer): VanillaNode =
        try {
            VanillaNode(server, this).also {
                it.start()
                log.info("OgCloud is running, version {}", integrationVersion)
            }
        } catch (e: Exception) {
            log.error("OgCloud could not start, so the server stops instead of taking unchecked logins", e)
            server.halt(false)
            throw e
        }

    private companion object {
        const val MOD_ID = "ogcloud"
    }
}
