package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import java.util.List;
import java.util.stream.Collectors;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Signs stay as they are when somebody writes on them what they may not (D-0364, D-0366). */
@Mixin(SignBlockEntity.class)
abstract class SignBlockEntityMixin {
    @Inject(method = "updateSignText", at = @At("HEAD"), cancellable = true)
    private void ogcloud$wrote(Player player, SignTextSlot slot, List<FilteredText> lines, CallbackInfo write) {
        SignBlockEntity sign = (SignBlockEntity) (Object) this;
        if (!(player instanceof ServerPlayer writer) || !player.getUUID().equals(sign.getPlayerWhoMayEdit())) return;
        String written = lines.stream().map(FilteredText::raw).filter(line -> !line.isBlank()).collect(Collectors.joining(" "));
        if (written.isEmpty()) return;
        VanillaHooks hooks = ((OgCloudServer) writer.level().getServer()).ogcloud$hooks();
        if (hooks == null || hooks.mayWrite(writer, List.of(written))) return;
        // As after a change: others may edit it, and the client, which shows what was typed already, hears what stands there.
        sign.setAllowedPlayerEditor(null);
        writer.level().sendBlockUpdated(sign.getBlockPos(), sign.getBlockState(), sign.getBlockState(), 3);
        write.cancel();
    }
}
