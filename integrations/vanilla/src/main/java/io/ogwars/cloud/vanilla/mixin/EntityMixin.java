package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** What reaches a hidden player, or tells of their steps: arrows, pressure plates and tripwires, sculk (D-0363). */
@Mixin(Entity.class)
abstract class EntityMixin {
    @Inject(method = "canBeHitByProjectile", at = @At("HEAD"), cancellable = true)
    private void ogcloud$hit(CallbackInfoReturnable<Boolean> hits) {
        if (OgCloudServer.hides((Entity) (Object) this)) hits.setReturnValue(false);
    }

    /** The block they stand on, such as redstone ore or a sculk sensor, feels nothing. */
    @ModifyVariable(method = "applyEffectsFromBlocks(Ljava/util/List;)V", at = @At("STORE"), ordinal = 0)
    private BlockState ogcloud$stoodOn(BlockState block) {
        return OgCloudServer.hides((Entity) (Object) this) ? Blocks.AIR.defaultBlockState() : block;
    }

    @Inject(method = {"isIgnoringBlockTriggers", "dampensVibrations"}, at = @At("HEAD"), cancellable = true)
    private void ogcloud$steps(CallbackInfoReturnable<Boolean> silent) {
        if (OgCloudServer.hides((Entity) (Object) this)) silent.setReturnValue(true);
    }
}
