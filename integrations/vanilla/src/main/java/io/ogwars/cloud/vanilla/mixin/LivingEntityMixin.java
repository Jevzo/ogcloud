package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Mobs take no notice of a hidden player, and nobody bumps into them (D-0363). */
@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
    @Inject(method = {"canBeSeenByAnyone", "isPushable"}, at = @At("HEAD"), cancellable = true)
    private void ogcloud$there(CallbackInfoReturnable<Boolean> there) {
        if (OgCloudServer.hides((LivingEntity) (Object) this)) there.setReturnValue(false);
    }

    @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true)
    private void ogcloud$push(CallbackInfo push) {
        if (OgCloudServer.hides((LivingEntity) (Object) this)) push.cancel();
    }
}
