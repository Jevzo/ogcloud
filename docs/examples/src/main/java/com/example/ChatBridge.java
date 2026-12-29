package com.example;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.proxy.Player;
import io.ogwars.cloud.sdk.OgCloudProxy;
import java.util.function.Consumer;

public final class ChatBridge {
    private final OgCloudProxy proxy;
    private final Consumer<String> discord;

    ChatBridge(OgCloudProxy proxy, Consumer<String> discord) {
        this.proxy = proxy;
        this.discord = discord;
    }

    //#region bridge
    @Subscribe
    public void onChat(PlayerChatEvent event) {
        Player player = event.getPlayer();
        proxy.getModeration().isMuted(player.getUniqueId()).thenAccept(muted -> {
            if (!muted) discord.accept(player.getUsername() + ": " + event.getMessage());
        });
    }
    //#endregion
}
