package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.waypoints.WaypointTransmitter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The locator bar shows no hidden player (D-0363). */
@Mixin(WaypointTransmitter.class)
interface WaypointTransmitterMixin {
    @Inject(method = "doesSourceIgnoreReceiver", at = @At("HEAD"), cancellable = true)
    private static void ogcloud$locate(LivingEntity source, ServerPlayer receiver, CallbackInfoReturnable<Boolean> ignores) {
        if (source instanceof ServerPlayer player && !OgCloudServer.sees(receiver, player)) ignores.setReturnValue(true);
    }
}
