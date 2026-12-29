package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Players joining, respawning, leaving and chatting, on the server thread, whichever loader runs. */
@Mixin(PlayerList.class)
abstract class PlayerListMixin {
    @Shadow
    @Final
    private MinecraftServer server;

    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void ogcloud$joined(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo join) {
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        if (hooks != null) hooks.joined(player);
    }

    @Inject(method = "remove", at = @At("HEAD"))
    private void ogcloud$left(ServerPlayer player, CallbackInfo leave) {
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        if (hooks != null) hooks.left(player);
    }

    /**
     * Ahead of Fabric API's chat events, whose order is the usual 1000, so no other mod passes on what a muted player
     * wrote (D-0364). NeoForge's come earlier, and its mod asks there.
     */
    @Inject(
        method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V",
        at = @At("HEAD"),
        cancellable = true,
        order = 900
    )
    private void ogcloud$muted(PlayerChatMessage message, ServerPlayer sender, ChatType.Bound chatType, CallbackInfo broadcast) {
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        if (hooks != null && !hooks.mayWrite(sender)) broadcast.cancel();
    }

    /**
     * A chat line in the rank's format, unless a mod gave it a chat type of its own. It replaces only the last step, so
     * vanilla's spam check still runs, and so do Fabric API's chat events, through which mods mute players.
     */
    @Inject(
        method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/players/PlayerList;broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Ljava/util/function/Predicate;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V"
        ),
        cancellable = true
    )
    private void ogcloud$rankChat(PlayerChatMessage message, ServerPlayer sender, ChatType.Bound chatType, CallbackInfo broadcast) {
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        if (hooks != null && chatType.chatType().is(ChatType.CHAT) && hooks.chat(sender, message.decoratedContent())) {
            broadcast.cancel();
        }
    }

    // A respawn makes a new player object and a fresh client world.
    @Inject(method = "respawn", at = @At("RETURN"))
    private void ogcloud$respawned(
        ServerPlayer old,
        boolean keepAllPlayerData,
        Entity.RemovalReason reason,
        CallbackInfoReturnable<ServerPlayer> respawn
    ) {
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        if (hooks != null) hooks.respawned(respawn.getReturnValue());
    }
}
