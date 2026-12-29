package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.EndPortalBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Portals that stood in the world before keep their blocks, but no longer what Minecraft does with whoever is in them. */
@Mixin({NetherPortalBlock.class, EndPortalBlock.class})
abstract class PortalBlockMixin {
    @Inject(method = "entityInside", at = @At("HEAD"), cancellable = true)
    private void ogcloud$inside(
            BlockState state, Level level, BlockPos pos, Entity entity, InsideBlockEffectApplier effects, boolean precise, CallbackInfo inside) {
        if (level.getServer() == null) return;
        VanillaHooks hooks = ((OgCloudServer) level.getServer()).ogcloud$hooks();
        if (hooks != null && hooks.movesPlayers(level, pos)) inside.cancel();
    }
}
