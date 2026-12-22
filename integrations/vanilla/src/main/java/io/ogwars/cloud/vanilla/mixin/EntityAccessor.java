package io.ogwars.cloud.vanilla.mixin;

import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The data slots an NPC's floating names set, without an entity of their own (D-0267). */
@Mixin(Entity.class)
public interface EntityAccessor {
    @Accessor("DATA_SHARED_FLAGS_ID")
    static EntityDataAccessor<Byte> ogcloud$sharedFlags() {
        throw new AssertionError("replaced by Mixin");
    }

    @Accessor("DATA_CUSTOM_NAME")
    static EntityDataAccessor<Optional<Component>> ogcloud$customName() {
        throw new AssertionError("replaced by Mixin");
    }

    @Accessor("DATA_CUSTOM_NAME_VISIBLE")
    static EntityDataAccessor<Boolean> ogcloud$customNameVisible() {
        throw new AssertionError("replaced by Mixin");
    }
}
