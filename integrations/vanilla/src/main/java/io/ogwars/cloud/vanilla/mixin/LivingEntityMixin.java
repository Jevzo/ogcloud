package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Mobs take no notice of a hidden player, nobody bumps into them, and nothing shows where they land (D-0363). */
@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
    @Inject(method = {"canBeSeenByAnyone", "isPushable"}, at = @At("HEAD"), cancellable = true)
    private void ogcloud$there(CallbackInfoReturnable<Boolean> there) {
        if (OgCloudServer.hides((LivingEntity) (Object) this)) there.setReturnValue(false);
    }

    /** As if they fell on nothing: no dust, no trampled field. */
    @ModifyVariable(method = "checkFallDamage", at = @At("HEAD"), argsOnly = true)
    private BlockState ogcloud$fellOn(BlockState ground) {
        return OgCloudServer.hides((LivingEntity) (Object) this) ? Blocks.AIR.defaultBlockState() : ground;
    }

    @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true)
    private void ogcloud$push(CallbackInfo push) {
        if (OgCloudServer.hides((LivingEntity) (Object) this)) push.cancel();
    }
}
