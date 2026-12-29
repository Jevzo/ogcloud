package io.ogwars.cloud.vanilla;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/** The server OgCloud's mod runs on, with its hooks; mixed into {@code MinecraftServer}, so no static state holds them. */
public interface OgCloudServer {
    void ogcloud$hooks(VanillaHooks hooks);

    @Nullable VanillaHooks ogcloud$hooks();

    /** Whether {@code entity} is a player who hides (D-0363). */
    static boolean hides(@Nullable Entity entity) {
        if (!(entity instanceof ServerPlayer player)) return false;
        VanillaHooks hooks = ((OgCloudServer) player.level().getServer()).ogcloud$hooks();
        return hooks != null && hooks.hides(player);
    }

    /** Whether {@code viewer} may know that {@code player} is here; the console, null, knows of everybody. */
    static boolean sees(@Nullable ServerPlayer viewer, ServerPlayer player) {
        VanillaHooks hooks = ((OgCloudServer) player.level().getServer()).ogcloud$hooks();
        return hooks == null || hooks.sees(viewer, player);
    }
}
