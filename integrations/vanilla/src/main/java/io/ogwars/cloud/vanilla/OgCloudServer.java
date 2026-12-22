package io.ogwars.cloud.vanilla;

import org.jspecify.annotations.Nullable;

/** The server OgCloud's mod runs on, with its hooks; mixed into {@code MinecraftServer}, so no static state holds them. */
public interface OgCloudServer {
    void ogcloud$hooks(VanillaHooks hooks);

    @Nullable VanillaHooks ogcloud$hooks();
}
