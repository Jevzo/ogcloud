package io.ogwars.cloud.vanilla.mixin;

import com.mojang.authlib.GameProfile;
import io.ogwars.cloud.node.core.forwarding.ForwardedLogin;
import io.ogwars.cloud.vanilla.forwarding.ForwardedConnection;
import io.ogwars.cloud.vanilla.forwarding.ForwardedProfiles;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Every login path verifies one profile; a forwarded player's is the one the proxy sent, not an offline one. */
@Mixin(ServerLoginPacketListenerImpl.class)
abstract class ServerLoginPacketListenerImplMixin {
    @Shadow
    @Final
    private Connection connection;

    @ModifyVariable(method = "startClientVerification", at = @At("HEAD"), argsOnly = true)
    private GameProfile ogcloud$forwardedProfile(GameProfile offline) {
        ForwardedLogin login = ((ForwardedConnection) connection).ogcloud$forwarded();
        return login == null ? offline : ForwardedProfiles.INSTANCE.of(login, offline.name());
    }
}
