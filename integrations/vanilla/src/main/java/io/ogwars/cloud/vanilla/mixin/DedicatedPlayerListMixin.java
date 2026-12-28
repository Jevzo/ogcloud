package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.players.NameAndId;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Hidden players take no place, so a full server takes them, and somebody else in what would be theirs (D-0363). */
@Mixin(DedicatedPlayerList.class)
abstract class DedicatedPlayerListMixin {
    @Shadow
    public abstract DedicatedServer getServer();

    @Inject(method = "canBypassPlayerLimit", at = @At("HEAD"), cancellable = true)
    private void ogcloud$room(NameAndId player, CallbackInfoReturnable<Boolean> admitted) {
        VanillaHooks hooks = ((OgCloudServer) getServer()).ogcloud$hooks();
        if (hooks != null && hooks.admitsPastLimit(player.id())) admitted.setReturnValue(true);
    }
}
