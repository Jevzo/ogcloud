package io.ogwars.cloud.neoforge

import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerPlayer
import net.neoforged.neoforge.server.permission.handler.DefaultPermissionHandler
import net.neoforged.neoforge.server.permission.handler.IPermissionHandler
import net.neoforged.neoforge.server.permission.nodes.PermissionDynamicContext
import net.neoforged.neoforge.server.permission.nodes.PermissionNode
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes
import java.util.UUID

/**
 * NeoForge's permission handler while OgCloud runs (D-0262): a rank's node grants a mod's boolean permission of that
 * name, as Paper's permissions do for plugins; everything else is NeoForge's default answer.
 */
class OgCloudPermissions(
    nodes: Collection<PermissionNode<*>>,
    private val grants: (player: UUID, node: String) -> Boolean,
) : IPermissionHandler {
    private val fallback = DefaultPermissionHandler(nodes)

    override fun getIdentifier(): Identifier = ID

    override fun getRegisteredNodes(): Set<PermissionNode<*>> = fallback.registeredNodes

    override fun <T : Any> getPermission(
        player: ServerPlayer,
        node: PermissionNode<T>,
        vararg context: PermissionDynamicContext<*>,
    ): T = granted(player.uuid, node) ?: fallback.getPermission(player, node, *context)

    override fun <T : Any> getOfflinePermission(
        player: UUID,
        node: PermissionNode<T>,
        vararg context: PermissionDynamicContext<*>,
    ): T = granted(player, node) ?: fallback.getOfflinePermission(player, node, *context)

    // Only boolean nodes have an answer a rank can give; the type check makes the cast safe.
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> granted(
        player: UUID,
        node: PermissionNode<T>,
    ): T? = if (node.type == PermissionTypes.BOOLEAN && grants(player, node.nodeName)) true as T else null

    companion object {
        /** The name the catalog's overlay selects in NeoForge's config (D-0262). */
        val ID: Identifier = Identifier.fromNamespaceAndPath("ogcloud", "ranks")
    }
}
