package io.ogwars.cloud.examples.lobby

import io.ogwars.cloud.examples.api.Network
import io.ogwars.cloud.examples.core.data.Database
import io.ogwars.cloud.examples.core.data.Migrations
import io.ogwars.cloud.examples.core.data.Workers
import io.ogwars.cloud.examples.core.text.Texts
import io.ogwars.cloud.examples.lobby.menu.Menus
import io.ogwars.cloud.examples.lobby.world.Builders
import io.ogwars.cloud.examples.lobby.world.Protection
import io.ogwars.cloud.sdk.OgCloud
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import java.time.Clock
import java.util.logging.Level

/** The plugin itself. */
class LobbyPlugin : JavaPlugin() {
    private val workers = Workers()
    private var parts: LobbyParts? = null

    override fun onEnable() {
        val builders = Builders(server::getWorlds)
        try {
            val protection = Protection(builders).also { it.register(this) }
            val config = config()
            protection.opensDoors = config.part("world").switch("doors", false)
            val parts = start(builders, config).also { this.parts = it }
            listOf(
                parts.arrival,
                LobbyListener(parts),
                Menus(),
            ).forEach { server.pluginManager.registerEvents(it, this) }
        } catch (e: Exception) {
            // Without this plugin players could take the map apart.
            logger.log(Level.SEVERE, "The lobby cannot start, so its server stops", e)
            server.shutdown()
        }
    }

    private fun config(): Config {
        saveDefaultConfig()
        return Config.read(server, dataFolder.resolve("config.yml"))
    }

    private fun start(
        builders: Builders,
        config: Config,
    ): LobbyParts {
        val network =
            requireNotNull(server.servicesManager.load(Network::class.java)) { "The Network plugin did not start" }
        val database = Database(network.database, workers)
        // The Network plugin makes the tables that these lead to.
        database.prepare(Migrations("lobby", javaClass))
        val texts = Texts.read(dataFolder.toPath(), javaClass)
        val lobby = Lobby(this, OgCloud.server(), network, database, texts, Clock.systemUTC())
        val name = config.part("world").text("name")
        val world = server.getWorld(name) ?: config.part("world").wrong("name", "is no world of this server: $name")
        return LobbyParts(lobby, builders, config, world)
    }

    override fun onDisable() {
        workers.close()
    }

    override fun onCommand(
        sender: CommandSender,
        command: Command,
        label: String,
        args: Array<out String>,
    ): Boolean {
        val player = sender as? Player ?: return false
        val parts = parts ?: return false
        when (command.name) {
            "spawn" -> parts.arrival.bring(player)
            "snow" -> parts.toggleSnow(player)
            "build" -> parts.toggleBuilding(player)
        }
        return true
    }
}
