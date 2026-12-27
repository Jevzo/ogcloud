package com.example;

import io.ogwars.cloud.sdk.OgCloudServer;
import io.ogwars.cloud.sdk.RoutingStrategy;

final class GuideNpc {
    private GuideNpc() {}

    static void spawn(OgCloudServer server) {
        //#region npc
        server.getNpcs()
                .create("guide")
                .location("world", 0.5, 65, 0.5, 180f, 0f)
                .title("<gradient:#e0a12b:#f0b849>BedWars</gradient>")
                .subtitle("<gray>Click to play")
                .lookAtPlayers(true)
                .onClick(click -> server.transferPlayerToGroup(
                        click.getPlayer(), "bedwars", RoutingStrategy.MOST_FILLED))
                .spawn();
        //#endregion
    }
}
