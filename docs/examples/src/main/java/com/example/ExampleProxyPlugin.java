package com.example;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import io.ogwars.cloud.sdk.OgCloud;
import io.ogwars.cloud.sdk.OgCloudProxy;
import org.slf4j.Logger;

@Plugin(
        id = "example",
        name = "Example",
        version = "1.0",
        dependencies = @Dependency(id = "ogcloud"))
public final class ExampleProxyPlugin {
    private final Logger logger;

    @Inject
    public ExampleProxyPlugin(Logger logger) {
        this.logger = logger;
    }

    @Subscribe
    public void onStart(ProxyInitializeEvent event) {
        OgCloudProxy proxy = OgCloud.proxy();
        logger.info("This is the proxy {}", proxy.getServerId());
    }
}
