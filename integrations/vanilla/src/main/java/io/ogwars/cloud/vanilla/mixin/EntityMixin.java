package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** What reaches a hidden player, or tells of their steps: arrows, pressure plates and tripwires, sculk (D-0363). */
@Mixin(Entity.class)
abstract class EntityMixin {
    @Inject(method = "canBeHitByProjectile", at = @At("HEAD"), cancellable = true)
    private void ogcloud$hit(CallbackInfoReturnable<Boolean> hits) {
        if (OgCloudServer.hides((Entity) (Object) this)) hits.setReturnValue(false);
    }

    @Inject(method = {"isIgnoringBlockTriggers", "dampensVibrations"}, at = @At("HEAD"), cancellable = true)
    private void ogcloud$steps(CallbackInfoReturnable<Boolean> silent) {
        if (OgCloudServer.hides((Entity) (Object) this)) silent.setReturnValue(true);
    }
}
