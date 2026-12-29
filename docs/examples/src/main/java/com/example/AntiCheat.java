package com.example;

import io.ogwars.cloud.sdk.Moderation;
import io.ogwars.cloud.sdk.OgCloudServer;
import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

final class AntiCheat {
    private final JavaPlugin plugin;
    private final Moderation moderation;

    AntiCheat(JavaPlugin plugin, OgCloudServer server) {
        this.plugin = plugin;
        this.moderation = server.getModeration();
    }

    void suspect(Player player) {
        //#region report
        moderation.report(player.getUniqueId(), "Reach over 4 blocks");
        //#endregion
    }

    void punish(Player player) {
        //#region punish
        moderation.punish(player.getUniqueId(), "Cheating").exceptionally(error -> {
            plugin.getLogger().log(Level.WARNING, "Not punished: " + player.getName(), error);
            return null;
        });
        //#endregion
    }
}
