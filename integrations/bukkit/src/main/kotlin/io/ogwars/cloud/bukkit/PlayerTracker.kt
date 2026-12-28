package io.ogwars.cloud.bukkit

import io.ogwars.cloud.node.core.world.PlayerPlaces
import io.ogwars.cloud.node.core.world.Position
import io.ogwars.cloud.npc.NpcHub
import io.ogwars.cloud.npc.NpcViewer
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalViewer
import io.ogwars.cloud.portal.PortalWands
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.protocol.player.User
import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.entity.Entity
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

/** Whoever has to know where players are: told on the player's own thread, of every step and turn. */
interface PlayerFollower {
    fun moved(
        player: Player,
        at: Position,
    )

    /** Something else put them [at] a place, so they did not walk there. */
    fun teleported(
        player: Player,
        at: Position,
    ) = moved(player, at)

    /** Back to life [at] a place they did not walk to. */
    fun respawned(
        player: Player,
        at: Position,
    ) = moved(player, at)

    fun left(player: UUID)
}

/** PacketEvents knows a player once their connection is set up; until then there is nobody to send to. */
fun userOf(player: Player): User? = PacketEvents.getAPI().playerManager.getUser(player)

/** Shows the NPCs near a player (D-0136). */
class NpcFollower(
    private val hub: NpcHub<User>,
    private val userOf: (Player) -> User? = ::userOf,
) : PlayerFollower {
    override fun moved(
        player: Player,
        at: Position,
    ) {
        userOf(player)?.let { hub.moved(NpcViewer(player.uniqueId, at, it)) }
    }

    override fun left(player: UUID) = hub.left(player)
}

/** Shows the portals near a player and takes them through (D-0361). */
class PortalFollower(
    private val hub: PortalHub<Player>,
    private val wands: PortalWands<Player>,
) : PlayerFollower {
    override fun moved(
        player: Player,
        at: Position,
    ) = hub.moved(viewer(player, at))

    override fun teleported(
        player: Player,
        at: Position,
    ) = hub.teleported(viewer(player, at))

    override fun respawned(
        player: Player,
        at: Position,
    ) = hub.respawned(viewer(player, at))

    private fun viewer(
        player: Player,
        at: Position,
    ) = PortalViewer(player.uniqueId, at, stands(player), player)

    // As the client says it, which only decides where the player is put back to.
    private fun stands(body: Entity) = body.isOnGround

    override fun left(player: UUID) {
        wands.left(player)
        hub.left(player)
    }
}

/** Follows every player of the server for the [followers]. */
class PlayerTracker(
    private val line: BukkitLine,
    private val followers: List<PlayerFollower>,
) : Listener {
    private val seen = ConcurrentHashMap<UUID, Position>()

    /** Also those whose moves no event reports, like the ones who ride. */
    fun start() =
        line.watchPlayers { player ->
            val at = player.location
            if (seen[player.uniqueId] != at.toPosition()) show(player, at)
        }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) = show(event.player, event.player.location)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onMove(event: PlayerMoveEvent) = show(event.player, event.to)

    // A move event by its class, but Bukkit hands it only to listeners of its own.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onTeleport(event: PlayerTeleportEvent) = tell(event.player, event.to) { player, at -> teleported(player, at) }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldChange(event: PlayerChangedWorldEvent) = show(event.player, event.player.location)

    @EventHandler(priority = EventPriority.MONITOR)
    fun onRespawn(event: PlayerRespawnEvent) =
        tell(event.player, event.respawnLocation) { player, at -> respawned(player, at) }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        seen.remove(event.player.uniqueId)
        followers.forEach { it.left(event.player.uniqueId) }
    }

    private fun show(
        player: Player,
        at: Location,
    ) = tell(player, at) { who, where -> moved(who, where) }

    private fun tell(
        player: Player,
        at: Location,
        what: PlayerFollower.(Player, Position) -> Unit,
    ) {
        val position = at.toPosition()
        seen[player.uniqueId] = position
        followers.forEach { it.what(player, position) }
    }
}

/** Where players stand, and how the line moves them. */
class BukkitPlaces(
    private val server: Server,
    private val line: BukkitLine,
) : PlayerPlaces {
    override fun position(player: UUID): Position? = server.getPlayer(player)?.location?.toPosition()

    override fun teleport(
        player: UUID,
        to: Position,
    ): Boolean {
        val online = server.getPlayer(player) ?: return false
        val world = server.getWorld(to.world) ?: return false
        line.teleport(online, Location(world, to.x, to.y, to.z, to.yaw, to.pitch))
        return true
    }
}

fun Location.toPosition() = Position(world.name, x, y, z, yaw, pitch)
