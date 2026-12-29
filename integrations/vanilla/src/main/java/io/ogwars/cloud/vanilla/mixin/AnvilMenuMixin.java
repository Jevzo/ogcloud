package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.StringUtil;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AnvilMenu;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** An anvil gives no name its player may not write (D-0364, D-0366); a repair keeps the old one. */
@Mixin(AnvilMenu.class)
abstract class AnvilMenuMixin {
    @Shadow
    private @Nullable String itemName;

    @Inject(method = "mayPickup", at = @At("RETURN"), cancellable = true)
    private void ogcloud$take(Player player, boolean hasItem, CallbackInfoReturnable<Boolean> take) {
        if (!take.getReturnValue() || !(player instanceof ServerPlayer taker) || StringUtil.isBlank(itemName)) return;
        String before = ((AnvilMenu) (Object) this).getSlot(AnvilMenu.INPUT_SLOT).getItem().getHoverName().getString();
        if (before.equals(itemName)) return;
        VanillaHooks hooks = ((OgCloudServer) taker.level().getServer()).ogcloud$hooks();
        if (hooks != null && !hooks.mayWrite(taker, List.of(itemName))) take.setReturnValue(false);
    }
}
