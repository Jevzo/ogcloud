package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.network.Connection;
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

/** Players joining, respawning and leaving, on the server thread, whichever loader runs. */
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
