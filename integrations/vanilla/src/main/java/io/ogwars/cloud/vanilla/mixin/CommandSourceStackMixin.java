package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Commands suggest no hidden players (D-0363). */
@Mixin(CommandSourceStack.class)
abstract class CommandSourceStackMixin {
    @Shadow
    @Final
    private MinecraftServer server;

    @Shadow
    public abstract ServerPlayer getPlayer();

    @Inject(method = "getOnlinePlayerNames", at = @At("RETURN"), cancellable = true)
    private void ogcloud$suggest(CallbackInfoReturnable<Collection<String>> suggested) {
        Set<String> unseen = server.getPlayerList().getPlayers().stream()
            .filter(player -> !OgCloudServer.sees(getPlayer(), player))
            .map(player -> player.getGameProfile().name())
            .collect(Collectors.toSet());
        if (unseen.isEmpty()) return;
        suggested.setReturnValue(suggested.getReturnValue().stream().filter(name -> !unseen.contains(name)).toList());
    }
}
