package io.ogwars.cloud.bukkit

import io.ogwars.cloud.contracts.events.v1.NodeType
import io.ogwars.cloud.node.core.command.CommandTree
import io.ogwars.cloud.node.core.format.TeamBoards
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.runtime.NodePod
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.visibility.Sight
import io.ogwars.cloud.npc.HubRuntimeNpcs
import io.ogwars.cloud.npc.NpcCommands
import io.ogwars.cloud.npc.NpcPackets
import io.ogwars.cloud.npc.npcHub
import io.ogwars.cloud.portal.PortalCommands
import io.ogwars.cloud.portal.PortalHub
import io.ogwars.cloud.portal.PortalWands
import io.ogwars.cloud.portal.portalHub
import io.ogwars.cloud.sdk.OgCloud
import io.ogwars.cloud.sdk.OgCloudInternalApi
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.protocol.player.User
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import java.time.Clock
import java.util.logging.Logger

/**
 * Everything a Paper, Folia or PandaSpigot server runs while it is up, connected to the gateway (D-0008). The plugins
 * bring only their [BukkitLine], NPC packets, portal blocks, tablist team [boards] and the listeners that differ (D-0138); Folia also its
 * own [ticks] (D-0135).
 */
class BackendNode(
    private val plugin: Plugin,
    private val line: BukkitLine,
    npcPackets: NpcPackets<User>,
    private val portalBlocks: BukkitPortalBlocks,
    boards: TeamBoards<Player>,
    integrationVersion: String,
    private val ticks: TickSource = TickSampler(),
) : AutoCloseable {
    private val server = plugin.server
    private val pod = NodePod(NodeType.NODE_TYPE_BACKEND, integrationVersion)
    val identity = pod.identity
    private val tablist =
        TeamTablist(BukkitPlayers(server), boards, pod.texts, { runtime.visibility }) { runtime.permissions.rank(it) }

    /** Who sees whom, for the one line that has to look after it (D-0363). */
    val sight: Sight<Player> = Sight(server::getOnlinePlayers, Player::getUniqueId, { runtime.visibility }, line)
    private val places = BukkitPlaces(server, line)
    private val npcs = pod.npcHub(npcPackets) { runtime }
    val portals: PortalHub<Player> = pod.portalHub(portalBlocks, places) { runtime }
    private val wands = PortalWands(portals, portalBlocks, pod.scheduler, Clock.systemUTC())
    private val wand = PortalWand(server, line, pod.messages)
    private val packetListeners = mutableListOf<PacketListenerCommon>()
    val runtime: ServerRuntime =
        ServerRuntime(
            identity,
            BukkitPlatform(server, identity.serverId, tablist, npcs, portals, sight, line, ticks),
            pod.connection.queries,
            pod.messages,
            pod.texts,
            pod.scheduler,
            pod.connection.callbacks,
            HubRuntimeNpcs(npcs) { player, task -> server.getPlayer(player)?.let { line.player(it, task) } },
            sessionOf = pod.connection::session,
        )

    init {
        listen(NpcClicks(npcs))
        listen(NpcRespawns(npcs))
    }

    /** Has [listener] see every packet until the node closes. */
    fun listen(listener: PacketListener) {
        packetListeners +=
            PacketEvents.getAPI().eventManager.registerListener(listener, PacketListenerPriority.NORMAL)
    }

    /** Registers the shared listeners, [extras] and `/ogcloud`, installs the SDK and connects. */
    @OptIn(OgCloudInternalApi::class)
    fun start(vararg extras: Listener) {
        val tracker = PlayerTracker(line, listOf(NpcFollower(npcs), PortalFollower(portals, wands)))
        val listeners = BackendListeners(runtime, pod.forwardingTokens(), tablist, sight, plugin.logger)
        val clicks = PortalClicks(portals, wands, wand, portalBlocks, line, pod.messages)
        val rules = listOf(WritingListener(runtime, line), HiddenListener(runtime.visibility, runtime::toNobody))
        (listOf(listeners, tracker, clicks) + rules + extras)
            .forEach { server.pluginManager.registerEvents(it, plugin) }
        ticks.start(plugin)
        tracker.start()
        line.everySecond(tablist::settle)
        val npcCommands =
            NpcCommands(npcs, pod.messages, pod.texts, identity.groupId, places, runtime::requestNpcChange)
        val portalCommands =
            PortalCommands(
                portals,
                wands,
                pod.messages,
                identity.groupId,
                places,
                pod.connection.queries,
                wand::give,
                runtime::requestPortalChange,
            )
        val subcommands = npcCommands.subcommands + portalCommands.subcommands
        val command = checkNotNull(server.getPluginCommand(COMMAND)) { "plugin.yml lacks /$COMMAND" }
        command.executor = BukkitCommand(CommandTree(pod.messages, subcommands, Message.INFO), line)
        OgCloud.install(runtime.api)
        runtime.start()
        npcs.start()
        portals.start()
        server.onlinePlayers.forEach(listeners::joined)
    }

    @OptIn(OgCloudInternalApi::class)
    override fun close() {
        OgCloud.install(null)
        server.onlinePlayers.forEach(PermissionInjector::remove)
        PacketEvents.getAPI().eventManager.unregisterListeners(*packetListeners.toTypedArray())
        runtime.close()
        pod.close()
    }

    private companion object {
        const val COMMAND = "ogcloud"
    }
}

/**
 * Runs a backend plugin's start; if it fails the server stops, because without OgCloud's handshake check it would
 * take any forwarded login (D-0065). The error goes on to Bukkit, which logs it with the plugin.
 */
fun enableOrStop(
    server: Server,
    logger: Logger,
    enable: () -> Unit,
) {
    try {
        enable()
    } catch (e: Throwable) {
        logger.severe("OgCloud could not start, so the server stops instead of taking unchecked logins")
        server.shutdown()
        throw e
    }
}
