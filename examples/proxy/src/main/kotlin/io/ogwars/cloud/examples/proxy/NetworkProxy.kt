package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.core.data.Connections
import io.ogwars.cloud.examples.core.data.Migrations
import io.ogwars.cloud.examples.core.data.Settings
import io.ogwars.cloud.examples.core.text.Texts
import io.ogwars.cloud.sdk.OgCloud
import com.google.inject.Inject
import com.velocitypowered.api.command.Command
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.plugin.annotation.DataDirectory
import com.velocitypowered.api.proxy.ProxyServer
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.util.random.RandomGenerator

/** The plugin itself: it connects to the database and puts [NetworkModules] to work on this proxy. */
class NetworkProxy
    @Inject
    constructor(
        private val proxy: ProxyServer,
        @param:DataDirectory private val folder: Path,
    ) {
        private var connections: Connections? = null
        private var modules: NetworkModules? = null

        // After OgCloud, whose SDK is there only once its own plugin has started.
        @Subscribe(priority = AFTER_OGCLOUD)
        fun onInitialize(
            @Suppress("UNUSED_PARAMETER") event: ProxyInitializeEvent,
        ) {
            val settings = Settings.read(folder.resolve("config.properties"), javaClass)
            val connections = Connections.open(folder, javaClass).also { this.connections = it }
            connections.database.prepare(Migrations("network", Migrations::class.java))
            val hub =
                Hub(
                    proxy,
                    OgCloud.proxy(),
                    connections.database,
                    Texts.read(folder, javaClass),
                    Clock.systemUTC(),
                    RandomGenerator.of("SecureRandom"),
                    settings.text("lobby"),
                )
            val modules = NetworkModules(hub).also { this.modules = it }
            proxy.eventManager.register(this, NetworkListeners(modules))
            modules.commands.forEach { (names, command) -> register(names, command) }
            modules.tasks.forEach { (every, task) -> repeat(every, task) }
        }

        @Subscribe
        fun onShutdown(
            @Suppress("UNUSED_PARAMETER") event: ProxyShutdownEvent,
        ) {
            modules?.close()
            connections?.close()
        }

        private fun register(
            names: List<String>,
            command: Command,
        ) {
            val meta =
                proxy.commandManager
                    .metaBuilder(names.first())
                    .aliases(*names.drop(1).toTypedArray())
                    .plugin(this)
                    .build()
            proxy.commandManager.register(meta, command)
        }

        private fun repeat(
            every: Duration,
            task: Runnable,
        ) {
            proxy.scheduler
                .buildTask(this, task)
                .delay(every)
                .repeat(every)
                .schedule()
        }

        private companion object {
            const val AFTER_OGCLOUD: Short = -100
        }
    }
