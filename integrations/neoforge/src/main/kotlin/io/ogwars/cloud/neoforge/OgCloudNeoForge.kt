package io.ogwars.cloud.neoforge

import io.ogwars.cloud.vanilla.ModLoader
import io.ogwars.cloud.vanilla.VanillaCommand
import io.ogwars.cloud.vanilla.VanillaNode
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.permissions.Permissions
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.EventPriority
import net.neoforged.fml.ModContainer
import net.neoforged.fml.common.Mod
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.RegisterCommandsEvent
import net.neoforged.neoforge.event.ServerChatEvent
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent
import net.neoforged.neoforge.event.server.ServerStoppedEvent
import net.neoforged.neoforge.event.server.ServerStoppingEvent
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent

/** OgCloud's NeoForge mod: it starts the shared vanilla node and answers NeoForge's permission checks (D-0262). */
@Mod(OgCloudNeoForge.MOD_ID, dist = [Dist.DEDICATED_SERVER])
class OgCloudNeoForge(
    container: ModContainer,
) : ModLoader {
    @Volatile
    private var node: VanillaNode? = null

    override val integrationVersion: String = container.modInfo.version.toString()
    override val asksForChat = true

    init {
        val events = NeoForge.EVENT_BUS
        events.addListener(RegisterCommandsEvent::class.java) { VanillaCommand.register(it.dispatcher) { node } }
        // Before the worlds load, as Fabric's SERVER_STARTING: until then the handshake mixin refuses logins (D-0065).
        events.addListener(ServerAboutToStartEvent::class.java) { node = VanillaNode.startOrStop(it.server, this) }
        events.addListener(ServerStoppingEvent::class.java) { node?.stopping() }
        events.addListener(ServerStoppedEvent::class.java) {
            node?.close()
            node = null
        }
        // Before any other mod hears what a muted player wrote, or what a chat rule holds back (D-0364, D-0366).
        events.addListener(EventPriority.HIGHEST, ServerChatEvent::class.java) { chat ->
            if (node?.maySay(chat.player, chat.rawText) == false) chat.isCanceled = true
        }
        events.addListener(PermissionGatherEvent.Handler::class.java) { event ->
            event.addPermissionHandler(OgCloudPermissions.ID) { nodes ->
                OgCloudPermissions(nodes) { player, permission -> node?.grants(player, permission) == true }
            }
        }
    }

    // NeoForge's permission nodes are registered objects, so a rank's plain node falls back to vanilla's operators.
    override fun permitted(
        player: ServerPlayer,
        node: String,
    ): Boolean = player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)

    companion object {
        const val MOD_ID = "ogcloud"
    }
}
