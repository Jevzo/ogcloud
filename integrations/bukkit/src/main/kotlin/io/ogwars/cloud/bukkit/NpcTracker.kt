package io.ogwars.cloud.bukkit

import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.npc.NpcLocation
import io.ogwars.cloud.npc.NpcPlaces
import io.ogwars.cloud.npc.NpcViewer
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.protocol.player.User
import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerTeleportEvent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Tells the NPC hub where players are (D-0136), and moves them for `/ogcloud npc`. */
class NpcTracker(
    private val server: Server,
    private val hub: NpcHub<User>,
    private val line: BukkitLine,
    // PacketEvents knows a player once their connection is set up; until then there is nobody to send to.
    private val userOf: (Player) -> User? = { PacketEvents.getAPI().playerManager.getUser(it) },
) : Listener,
    NpcPlaces {
    private val seen = ConcurrentHashMap<UUID, NpcLocation>()

    /** Follows the players whose moves no event reports, like those who ride. */
    fun start() =
        line.watchPlayers { player ->
            val at = player.location
            if (seen[player.uniqueId] != at.toNpcLocation()) show(player, at)
        }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) = show(event.player, event.player.location)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onMove(event: PlayerMoveEvent) = show(event.player, event.to)

    // A move event by its class, but Bukkit hands it only to listeners of its own.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onTeleport(event: PlayerTeleportEvent) = show(event.player, event.to)

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldChange(event: PlayerChangedWorldEvent) = show(event.player, event.player.location)

    @EventHandler(priority = EventPriority.MONITOR)
    fun onRespawn(event: PlayerRespawnEvent) = show(event.player, event.respawnLocation)

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        seen.remove(event.player.uniqueId)
        hub.left(event.player.uniqueId)
    }

    override fun location(player: UUID): NpcLocation? = server.getPlayer(player)?.location?.toNpcLocation()

    override fun teleport(
        player: UUID,
        location: NpcLocation,
    ): Boolean {
        val online = server.getPlayer(player) ?: return false
        val world = server.getWorld(location.world) ?: return false
        line.teleport(online, Location(world, location.x, location.y, location.z, location.yaw, location.pitch))
        return true
    }

    private fun show(
        player: Player,
        at: Location,
    ) {
        val user = userOf(player) ?: return
        val location = at.toNpcLocation()
        seen[player.uniqueId] = location
        hub.moved(NpcViewer(player.uniqueId, location, user))
    }

    private fun Location.toNpcLocation() = NpcLocation(world.name, x, y, z, yaw, pitch)
}
