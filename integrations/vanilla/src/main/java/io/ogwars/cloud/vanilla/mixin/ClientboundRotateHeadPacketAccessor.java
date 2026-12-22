package io.ogwars.cloud.vanilla.mixin;

import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Minecraft builds this packet only from an entity; an NPC is just an id (D-0267). */
@Mixin(ClientboundRotateHeadPacket.class)
public interface ClientboundRotateHeadPacketAccessor {
    @Mutable
    @Accessor("entityId")
    void ogcloud$setEntityId(int entityId);
}
