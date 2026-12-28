package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import java.util.List;
import java.util.function.Function;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.ListPlayersCommand;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** /list neither names nor counts hidden players (D-0363). */
@Mixin(ListPlayersCommand.class)
abstract class ListPlayersCommandMixin {
    @ModifyVariable(method = "format", at = @At("STORE"))
    private static List<ServerPlayer> ogcloud$listed(
        List<ServerPlayer> players, CommandSourceStack source, Function<ServerPlayer, Component> formatter) {
        return players.stream().filter(player -> OgCloudServer.sees(source.getPlayer(), player)).toList();
    }
}
