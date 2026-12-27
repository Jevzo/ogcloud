package com.example;

import io.ogwars.cloud.sdk.GameState;
import io.ogwars.cloud.sdk.OgCloudServer;

final class Round {
    private final OgCloudServer server;

    Round(OgCloudServer server) {
        this.server = server;
    }

    //#region round
    void start() {
        server.setGameState(GameState.INGAME);
        // Open the gates, hand out the kits …
    }

    void finish() {
        // Show who has won, and once everybody has seen it:
        server.setGameState(GameState.ENDING);
    }
    //#endregion
}
