package com.example;

import io.ogwars.cloud.sdk.GameState;
import io.ogwars.cloud.sdk.OgCloudServer;
import io.ogwars.cloud.sdk.PlayerLocation;
import io.ogwars.cloud.sdk.PlayerRank;
import io.ogwars.cloud.sdk.RoutingStrategy;
import io.ogwars.cloud.sdk.ServerInfo;
import io.ogwars.cloud.sdk.ServerState;
import java.util.Comparator;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

final class ServersAndPlayers {
    private final JavaPlugin plugin;
    private final OgCloudServer server;

    ServersAndPlayers(JavaPlugin plugin, OgCloudServer server) {
        this.plugin = plugin;
        this.server = server;
    }

    void countPlayers() {
        //#region count
        server.servers("bedwars").thenAccept(servers -> {
            int players = servers.stream().mapToInt(ServerInfo::getPlayers).sum();
            plugin.getLogger().info(players + " play BedWars right now");
        });
        //#endregion
    }

    void showPlayers(Player player) {
        //#region thread
        server.servers("bedwars").thenAccept(servers -> {
            int players = servers.stream().mapToInt(ServerInfo::getPlayers).sum();
            // Back to the player's own thread, which works on Paper and on Folia.
            player.getScheduler().run(plugin, task -> player.setLevel(players), null);
        });
        //#endregion
    }

    void find() {
        //#region find
        server.findPlayer("Steve").thenAccept(found -> {
            var serverId = found.flatMap(PlayerLocation::getServerId);
            plugin.getLogger().info("Steve is on " + serverId.orElse("no server"));
        });
        //#endregion
    }

    void greet(Player player) {
        //#region rank
        server.rank(player.getUniqueId()).thenAccept(rank -> {
            String name = rank.map(PlayerRank::getName).orElse("player");
            player.sendMessage("Welcome back, " + name + "!");
        });
        //#endregion
    }

    void move(Player player) {
        //#region move
        server.transferPlayerToGroup(
                player.getUniqueId(), "lobby", RoutingStrategy.LEAST_FILLED);
        //#endregion
    }

    void kick(Player player) {
        //#region kick
        server.kickPlayer(player.getUniqueId(), "<red>You were away for too long.");
        //#endregion
    }

    void request() {
        //#region request
        server.requestServer("bedwars").whenComplete((serverId, error) -> {
            if (error == null) {
                plugin.getLogger().info(serverId + " is starting");
            } else {
                // Java wraps what went wrong; the cause is OgCloud's own reason.
                plugin.getLogger().warning("No new server: " + error.getCause().getMessage());
            }
        });
        //#endregion
    }

    void joinWaitingRound(Player player) {
        //#region waiting-round
        server.servers("bedwars").thenAccept(servers -> servers.stream()
                .filter(info -> info.getState() == ServerState.RUNNING)
                .filter(info -> info.getGameState() == GameState.LOBBY)
                .filter(info -> info.getPlayers() < info.getMaxPlayers())
                .max(Comparator.comparingInt(ServerInfo::getPlayers))
                .map(ServerInfo::getServerId)
                .ifPresent(serverId -> server.transferPlayer(player.getUniqueId(), serverId)));
        //#endregion
    }
}
