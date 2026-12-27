package com.example;

import io.ogwars.cloud.sdk.OgCloud;
import io.ogwars.cloud.sdk.OgCloudServer;
import org.bukkit.plugin.java.JavaPlugin;

public final class ExamplePlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        OgCloudServer server = OgCloud.server();
        getLogger().info("This server belongs to " + server.getGroupId());

        server.onReady(() -> getLogger().info("Connected to the network"));
    }
}
