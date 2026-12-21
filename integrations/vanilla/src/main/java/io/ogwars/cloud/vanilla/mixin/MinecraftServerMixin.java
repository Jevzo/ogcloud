package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.forwarding.GatedServer;
import io.ogwars.cloud.vanilla.forwarding.HandshakeGate;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin implements GatedServer {
    @Unique
    private volatile @Nullable HandshakeGate ogcloud$gate;

    @Override
    public void ogcloud$gate(HandshakeGate gate) {
        this.ogcloud$gate = gate;
    }

    @Override
    public @Nullable HandshakeGate ogcloud$gate() {
        return ogcloud$gate;
    }
}
