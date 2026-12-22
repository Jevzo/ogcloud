package io.ogwars.cloud.vanilla.mixin;

import java.util.List;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** NPCs are profiles without a player: Minecraft builds this packet only from real players (D-0267). */
@Mixin(ClientboundPlayerInfoUpdatePacket.class)
public interface ClientboundPlayerInfoUpdatePacketAccessor {
    @Mutable
    @Accessor("entries")
    void ogcloud$setEntries(List<ClientboundPlayerInfoUpdatePacket.Entry> entries);
}
