package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Items, arrows and experience stay where they are when a hidden player walks over them (D-0363). */
@Mixin(Player.class)
abstract class PlayerMixin {
    @Inject(method = "touch", at = @At("HEAD"), cancellable = true)
    private void ogcloud$touch(Entity entity, CallbackInfo touch) {
        if (OgCloudServer.hides((Player) (Object) this)) touch.cancel();
    }
}
