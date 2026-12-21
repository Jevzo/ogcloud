package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.node.core.forwarding.ForwardedLogin;
import io.ogwars.cloud.vanilla.forwarding.ForwardedConnection;
import java.net.SocketAddress;
import net.minecraft.network.Connection;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Connection.class)
abstract class ConnectionMixin implements ForwardedConnection {
    @Shadow
    private SocketAddress address;

    @Unique
    private @Nullable ForwardedLogin ogcloud$login;

    @Override
    public void ogcloud$forward(ForwardedLogin login, SocketAddress address) {
        this.ogcloud$login = login;
        // Bans, logs and plugins see the player's address, not the proxy's.
        this.address = address;
    }

    @Override
    public @Nullable ForwardedLogin ogcloud$forwarded() {
        return ogcloud$login;
    }
}
