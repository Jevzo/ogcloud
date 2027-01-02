package io.ogwars.cloud.examples.paper

import io.ogwars.cloud.examples.api.Network
import io.ogwars.cloud.examples.core.GameNetwork
import io.ogwars.cloud.examples.core.Signals
import io.ogwars.cloud.examples.core.data.Connections
import io.ogwars.cloud.examples.core.data.Migrations
import io.ogwars.cloud.sdk.OgCloud
import org.bukkit.plugin.ServicePriority
import org.bukkit.plugin.java.JavaPlugin
import java.time.Clock

/** The plugin itself: it connects to the database and offers [Network] to the other plugins of the server. */
class NetworkPaper : JavaPlugin() {
    private var connections: Connections? = null

    override fun onEnable() {
        val connections = Connections.open(dataFolder.toPath(), javaClass).also { this.connections = it }
        // A proxy made the tables long ago, unless this server is the network's first.
        connections.database.prepare(Migrations("network", Migrations::class.java))
        val network = GameNetwork(connections.database, Signals(OgCloud.server().liveChannels), Clock.systemUTC())
        server.servicesManager.register(Network::class.java, network, this, ServicePriority.Normal)
    }

    override fun onDisable() {
        connections?.close()
    }
}
