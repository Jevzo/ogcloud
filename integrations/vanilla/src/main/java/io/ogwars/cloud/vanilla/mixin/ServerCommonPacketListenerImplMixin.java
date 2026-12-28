package io.ogwars.cloud.vanilla.mixin;

import io.netty.channel.ChannelFutureListener;
import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every client's tablist without whom it may not see, on the one way all packets take (D-0363). */
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class ServerCommonPacketListenerImplMixin {
    private static final String SEND =
        "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V";

    @Shadow
    @Final
    protected MinecraftServer server;

    @ModifyVariable(method = SEND, at = @At("HEAD"), argsOnly = true, order = 900)
    private Packet<?> ogcloud$filter(Packet<?> packet) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl game)) return packet;
        VanillaHooks hooks = ((OgCloudServer) server).ogcloud$hooks();
        return hooks == null ? packet : hooks.withoutHidden(game.player, packet);
    }

    // An empty one would tell a curious client that somebody came whom it does not see.
    @Inject(method = SEND, at = @At("HEAD"), cancellable = true)
    private void ogcloud$drop(Packet<?> packet, @Nullable ChannelFutureListener listener, CallbackInfo send) {
        if (packet instanceof ClientboundPlayerInfoUpdatePacket update && update.entries().isEmpty()
            || packet instanceof ClientboundPlayerInfoRemovePacket removal && removal.profileIds().isEmpty()) {
            send.cancel();
        }
    }
}
