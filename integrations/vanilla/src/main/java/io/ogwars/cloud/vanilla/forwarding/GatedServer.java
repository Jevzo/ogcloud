package io.ogwars.cloud.vanilla.forwarding;

import org.jspecify.annotations.Nullable;

/** The server the mod gave its handshake gate; mixed into {@code MinecraftServer}, so no static state holds it. */
public interface GatedServer {
    void ogcloud$gate(HandshakeGate gate);

    @Nullable HandshakeGate ogcloud$gate();
}
