package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.forwarding.ForwardedConnection;
import io.ogwars.cloud.vanilla.forwarding.GatedServer;
import io.ogwars.cloud.vanilla.forwarding.HandshakeGate;
import io.ogwars.cloud.vanilla.forwarding.HandshakeOutcome;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerHandshakePacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Only OgCloud's proxies may forward players here (D-0065, D-0261); status pings pass, they carry no login. */
@Mixin(ServerHandshakePacketListenerImpl.class)
abstract class ServerHandshakePacketListenerImplMixin {
    @Shadow
    @Final
    private MinecraftServer server;

    @Shadow
    @Final
    private Connection connection;

    @Inject(method = "beginLogin", at = @At("HEAD"), cancellable = true)
    private void ogcloud$checkForwarding(ClientIntentionPacket packet, boolean transfer, CallbackInfo login) {
        HandshakeGate gate = ((GatedServer) server).ogcloud$gate();
        if (gate == null) {
            // Logins before OgCloud started cannot be checked, so none gets in.
            refuse(Component.literal("This server is still starting."), login);
            return;
        }
        HandshakeOutcome outcome = gate.check(packet.hostName(), connection.getRemoteAddress());
        if (outcome instanceof HandshakeOutcome.Forwarded forwarded) {
            ((ForwardedConnection) connection).ogcloud$forward(forwarded.getLogin(), forwarded.getAddress());
        } else if (outcome instanceof HandshakeOutcome.Refused refused) {
            refuse(refused.getReason(), login);
        }
    }

    private void refuse(Component reason, CallbackInfo login) {
        connection.setupOutboundProtocol(LoginProtocols.CLIENTBOUND);
        connection.send(new ClientboundLoginDisconnectPacket(reason));
        connection.disconnect(reason);
        login.cancel();
    }
}
