package com.example;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.ogwars.cloud.sdk.LiveChannels;
import io.ogwars.cloud.sdk.OgCloudServer;
import io.ogwars.cloud.sdk.Subscription;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

final class PartyChat implements AutoCloseable {
    private final LiveChannels channels;
    private final Subscription subscription;

    //#region chat
    PartyChat(JavaPlugin plugin, OgCloudServer server) {
        channels = server.getLiveChannels();
        subscription = channels.subscribe("example:party", message -> {
            // One type for each format, so that an older version of the plugin can tell.
            if (!message.getTypeId().equals("chat-v1")) return;
            String text = new String(message.payload(), UTF_8);
            Bukkit.getGlobalRegionScheduler()
                    .execute(plugin, () -> Bukkit.broadcast(Component.text(text)));
        });
    }

    void say(String text) {
        channels.publish("example:party", "chat-v1", text.getBytes(UTF_8));
    }

    @Override
    public void close() {
        subscription.close();
    }
    //#endregion
}
