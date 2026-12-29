package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Nobody but the team gets a hidden player's body, and nothing harms them but the void and /kill (D-0363). */
@Mixin(ServerPlayer.class)
abstract class ServerPlayerMixin {
    @Inject(method = "broadcastToPlayer", at = @At("HEAD"), cancellable = true)
    private void ogcloud$body(ServerPlayer viewer, CallbackInfoReturnable<Boolean> shows) {
        if (!OgCloudServer.sees(viewer, (ServerPlayer) (Object) this)) shows.setReturnValue(false);
    }

    @Inject(method = "hurtServer", at = @At("HEAD"), cancellable = true)
    private void ogcloud$harm(ServerLevel level, DamageSource source, float damage, CallbackInfoReturnable<Boolean> hurt) {
        if (!source.is(DamageTypeTags.BYPASSES_INVULNERABILITY) && OgCloudServer.hides((ServerPlayer) (Object) this)) {
            hurt.setReturnValue(false);
        }
    }
}
