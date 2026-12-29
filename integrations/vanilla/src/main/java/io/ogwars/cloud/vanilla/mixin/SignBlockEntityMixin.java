package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Signs stay as they are when a muted player writes on them (D-0364). */
@Mixin(SignBlockEntity.class)
abstract class SignBlockEntityMixin {
    @Inject(method = "updateSignText", at = @At("HEAD"), cancellable = true)
    private void ogcloud$wrote(Player player, SignTextSlot slot, List<FilteredText> lines, CallbackInfo write) {
        SignBlockEntity sign = (SignBlockEntity) (Object) this;
        if (!(player instanceof ServerPlayer writer) || !player.getUUID().equals(sign.getPlayerWhoMayEdit())) return;
        if (lines.stream().allMatch(line -> line.raw().isBlank())) return;
        VanillaHooks hooks = ((OgCloudServer) writer.level().getServer()).ogcloud$hooks();
        if (hooks == null || hooks.mayWrite(writer)) return;
        // As after a change: others may edit it, and the client, which shows what was typed already, hears what stands there.
        sign.setAllowedPlayerEditor(null);
        writer.level().sendBlockUpdated(sign.getBlockPos(), sign.getBlockState(), sign.getBlockState(), 3);
        write.cancel();
    }
}
