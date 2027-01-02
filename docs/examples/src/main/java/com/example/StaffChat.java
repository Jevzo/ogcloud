package com.example;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import io.ogwars.cloud.sdk.OgCloudProxy;
import net.kyori.adventure.text.Component;

final class StaffChat {
    private final ProxyServer velocity;
    private final OgCloudProxy proxy;

    StaffChat(ProxyServer velocity, OgCloudProxy proxy) {
        this.velocity = velocity;
        this.proxy = proxy;
    }

    void say(Player player, String text) {
        //#region may-write
        proxy.getModeration().mayWrite(player.getUniqueId(), text, "staff").thenAccept(may -> {
            // Otherwise the player has read why already.
            if (may) send(Component.text(player.getUsername() + ": " + text));
        });
        //#endregion
    }

    private void send(Component message) {
        velocity.getAllPlayers().stream()
                .filter(player -> player.hasPermission("example.staff"))
                .forEach(player -> player.sendMessage(message));
    }
}
