package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.visibility.Curtain
import io.ogwars.cloud.node.core.visibility.TablistClients
import io.ogwars.cloud.node.core.visibility.TablistClients.News
import io.ogwars.cloud.node.core.visibility.Visibility
import io.ogwars.cloud.vanilla.mixin.ClientboundPlayerInfoUpdatePacketAccessor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.Style
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action
import net.minecraft.server.level.ServerPlayer
import java.util.EnumSet
import java.util.Optional

/**
 * Hides players by Minecraft's own means: the mixins ask who may see whom wherever it matters, so what is left is to
 * have the server look again once that changes. On the server thread.
 */
internal class VanillaCurtain : Curtain<ServerPlayer> {
    private val changed = mutableSetOf<ServerPlayer>()

    override fun draw(
        viewer: ServerPlayer,
        player: ServerPlayer,
        seen: Boolean,
    ) {
        viewer.connection.send(
            if (seen) {
                ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(listOf(player))
            } else {
                ClientboundPlayerInfoRemovePacket(listOf(player.uuid))
            },
        )
        changed += player
    }

    override fun conceal(
        player: ServerPlayer,
        hidden: Boolean,
    ) {
        // Others may place a block where they stand, as if nobody were there.
        player.blocksBuilding = !hidden
        player.level().updateSleepingPlayerList()
    }

    /** Bodies and the locator bar, once for all who see somebody new or no longer. */
    fun tick() {
        for (player in changed) {
            if (player.isRemoved) continue
            player.level().chunkSource.move(player)
            player.level().waypointManager.updateWaypoint(player)
        }
        changed.clear()
    }
}

/** What Minecraft says of players to everybody, without those who hide (D-0363). */
internal class VanillaHiding(
    private val visibility: Visibility,
) {
    private val clients = TablistClients(visibility)

    fun left(viewer: ServerPlayer) = clients.gone(viewer.connection)

    fun filtered(
        viewer: ServerPlayer,
        packet: Packet<*>,
    ): Packet<*> =
        when (packet) {
            is ClientboundPlayerInfoUpdatePacket -> {
                val news = if (Action.ADD_PLAYER in packet.actions()) News.ADDED else News.CHANGED
                val told = packet.entries().filter { clients.hears(viewer.connection, viewer.uuid, it.profileId, news) }
                if (told.size == packet.entries().size) packet else playerInfo(packet.actions(), told)
            }

            is ClientboundPlayerInfoRemovePacket -> {
                val told =
                    packet.profileIds().filter { clients.hears(viewer.connection, viewer.uuid, it, News.REMOVED) }
                if (told.size == packet.profileIds().size) packet else ClientboundPlayerInfoRemovePacket(told)
            }

            else -> {
                packet
            }
        }

    /** A player's name carries who they are for whoever points at it, in whatever sentence it stands. */
    fun namesNobody(message: Component): Boolean =
        message
            .visit(
                FormattedText.StyledContentConsumer<Unit> { style, _ ->
                    val named = (style.hoverEvent as? HoverEvent.ShowEntity)?.entity?.uuid
                    if (named != null && visibility.isHidden(named)) Optional.of(Unit) else Optional.empty()
                },
                Style.EMPTY,
            ).isEmpty
}

/** The tablist's packet with these entries, which Minecraft makes only for all of a list of real players itself. */
internal fun playerInfo(
    actions: EnumSet<Action>,
    entries: List<ClientboundPlayerInfoUpdatePacket.Entry>,
): ClientboundPlayerInfoUpdatePacket =
    ClientboundPlayerInfoUpdatePacket(actions, emptyList()).also {
        (it as ClientboundPlayerInfoUpdatePacketAccessor).`ogcloud$setEntries`(entries)
    }
