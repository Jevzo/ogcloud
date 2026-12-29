package io.ogwars.cloud.vanilla.mixin;

import com.mojang.brigadier.ParseResults;
import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Commands for talking, such as /msg, which a mute or a chat rule may stop (D-0364, D-0366) and which find no hidden ones (D-0363). */
@Mixin(Commands.class)
abstract class CommandsMixin {
    @Shadow
    public abstract void performPrefixedCommand(CommandSourceStack sender, String command);

    @Inject(method = "performCommand", at = @At("HEAD"), cancellable = true)
    private void ogcloud$run(ParseResults<CommandSourceStack> command, String line, CallbackInfo run) {
        CommandSourceStack source = command.getContext().getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) return;
        VanillaHooks hooks = ((OgCloudServer) source.getServer()).ogcloud$hooks();
        if (hooks == null) return;
        if (!hooks.mayRun(player, line)) {
            run.cancel();
            return;
        }
        String instead = hooks.toNobody(player, line);
        if (instead == null) return;
        run.cancel();
        performPrefixedCommand(source, instead);
    }
}
