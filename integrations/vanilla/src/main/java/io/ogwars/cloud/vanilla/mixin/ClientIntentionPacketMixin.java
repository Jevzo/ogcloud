package io.ogwars.cloud.vanilla.mixin;

import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** BungeeGuard sends the forwarded profile in the handshake's host, far past vanilla's 255 characters (D-0065). */
@Mixin(ClientIntentionPacket.class)
abstract class ClientIntentionPacketMixin {
    @ModifyConstant(method = "<init>(Lnet/minecraft/network/FriendlyByteBuf;)V", constant = @Constant(intValue = 255))
    private static int ogcloud$forwardedHostLength(int vanilla) {
        return Short.MAX_VALUE;
    }
}
