package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Chat lines in the rank's format; only the broadcast is replaced, so vanilla's spam check still runs. */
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
}
