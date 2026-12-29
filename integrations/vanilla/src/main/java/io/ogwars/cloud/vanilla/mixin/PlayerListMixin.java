package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import java.util.List;
import java.util.function.Function;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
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

    @Shadow
    @Final
    private List<ServerPlayer> players;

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
     * wrote (D-0364), or what a chat rule holds back (D-0366). NeoForge's come earlier, and its mod asks there.
     */
    @Inject(
        method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V",
        at = @At("HEAD"),
        cancellable = true,
        order = 900
    )
    private void ogcloud$heldBack(PlayerChatMessage message, ServerPlayer sender, ChatType.Bound chatType, CallbackInfo broadcast) {
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        if (hooks != null && !hooks.mayBroadcast(sender, message.signedContent())) broadcast.cancel();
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

    /** Joins, leaves, deaths and advancements all come through here; those of a hidden player are nobody's news. */
    @Inject(
        method = "broadcastSystemMessage(Lnet/minecraft/network/chat/Component;Ljava/util/function/Function;Z)V",
        at = @At("HEAD"),
        cancellable = true,
        order = 900
    )
    private void ogcloud$announce(
        Component message, Function<ServerPlayer, Component> playerMessages, boolean overlay, CallbackInfo broadcast) {
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        if (hooks != null && !hooks.mayTell(message)) broadcast.cancel();
    }

    /** Sounds and the like of what a player does, whom the server leaves out since their client plays them itself. */
    @Inject(method = "broadcast", at = @At("HEAD"), cancellable = true)
    private void ogcloud$heard(
        @Nullable Player source,
        double x,
        double y,
        double z,
        double range,
        ResourceKey<Level> dimension,
        Packet<?> packet,
        CallbackInfo broadcast
    ) {
        if (!OgCloudServer.hides(source)) return;
        broadcast.cancel();
        for (ServerPlayer player : players) {
            boolean near = player.level().dimension() == dimension && player.distanceToSqr(x, y, z) < range * range;
            if (player != source && near && OgCloudServer.sees(player, (ServerPlayer) source)) player.connection.send(packet);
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
