package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.server.dedicated.DedicatedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A server holds the group's players per server, not server.properties' max-players (D-0134). */
@Mixin(DedicatedServer.class)
abstract class DedicatedServerMixin {
    @Inject(method = "getMaxPlayers", at = @At("HEAD"), cancellable = true)
    private void ogcloud$groupMaxPlayers(CallbackInfoReturnable<Integer> max) {
        VanillaHooks hooks = ((OgCloudServer) this).ogcloud$hooks();
        if (hooks != null) max.setReturnValue(hooks.getMaxPlayers());
    }
}
