package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Experience does not fly to somebody nobody sees (D-0363). */
@Mixin(ExperienceOrb.class)
abstract class ExperienceOrbMixin {
    @ModifyVariable(method = "followNearbyPlayer", at = @At("STORE"))
    private @Nullable Player ogcloud$follow(@Nullable Player nearest) {
        return OgCloudServer.hides(nearest) ? null : nearest;
    }
}
