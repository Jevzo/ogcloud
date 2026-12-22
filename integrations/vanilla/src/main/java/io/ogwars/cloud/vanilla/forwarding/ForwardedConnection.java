package io.ogwars.cloud.vanilla.forwarding;

import io.ogwars.cloud.node.core.forwarding.ForwardedLogin;
import java.net.SocketAddress;
import org.jspecify.annotations.Nullable;

/** A connection that remembers the login OgCloud's proxy forwarded; mixed into Minecraft's {@code Connection}. */
public interface ForwardedConnection {
    void ogcloud$forward(ForwardedLogin login, SocketAddress address);

    @Nullable ForwardedLogin ogcloud$forwarded();
}
