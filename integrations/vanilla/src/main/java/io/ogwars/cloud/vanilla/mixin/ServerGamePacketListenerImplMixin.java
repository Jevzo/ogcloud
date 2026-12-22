package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Chat lines in the rank's format, where only the broadcast is replaced, so vanilla's spam check still runs; and clicks
 * on NPCs, which are no entities of the world, so vanilla drops them.
 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerGamePacketListenerImplMixin {
    @Shadow
    public ServerPlayer player;

    @Redirect(
        method = "broadcastChatMessage",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/players/PlayerList;broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V"
        )
    )
    private void ogcloud$rankChat(PlayerList players, PlayerChatMessage message, ServerPlayer sender, ChatType.Bound chatType) {
        MinecraftServer server = sender.level().getServer();
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        if (hooks == null || !hooks.chat(sender, message.decoratedContent())) {
            players.broadcastChatMessage(message, sender, chatType);
        }
    }

    // Each runs once vanilla has moved the packet to the server thread.
    @Inject(method = "handleInteract", at = @At(value = "INVOKE", target = ENSURE_ON_SERVER_THREAD, shift = At.Shift.AFTER))
    private void ogcloud$npcInteract(ServerboundInteractPacket packet, CallbackInfo interact) {
        // A right click comes once for each hand; the main hand's counts.
        if (packet.hand() == InteractionHand.MAIN_HAND) npcClicked(packet.entityId(), true);
    }

    @Inject(method = "handleAttack", at = @At(value = "INVOKE", target = ENSURE_ON_SERVER_THREAD, shift = At.Shift.AFTER))
    private void ogcloud$npcAttack(ServerboundAttackPacket packet, CallbackInfo attack) {
        npcClicked(packet.entityId(), false);
    }

    private void npcClicked(int entityId, boolean rightClick) {
        VanillaHooks hooks = ((OgCloudServer) player.level().getServer()).ogcloud$hooks();
        if (hooks != null) hooks.npcClicked(player, entityId, rightClick);
    }

    private static final String ENSURE_ON_SERVER_THREAD =
        "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V";
}
