package io.ogwars.cloud.vanilla

import io.ogwars.cloud.contracts.events.v1.NodeType
import io.ogwars.cloud.node.core.command.CommandSender
import io.ogwars.cloud.node.core.command.CommandTree
import io.ogwars.cloud.node.core.format.ChatFormat
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.permission.Decision
import io.ogwars.cloud.node.core.runtime.NodePod
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.runtime.TickWindow
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.visibility.Sight
import io.ogwars.cloud.npc.HubRuntimeNpcs
import io.ogwars.cloud.npc.NpcCommands
import io.ogwars.cloud.npc.npcHub
import io.ogwars.cloud.portal.BlockPosition
import io.ogwars.cloud.portal.PortalCommands
import io.ogwars.cloud.portal.PortalWands
import io.ogwars.cloud.portal.portalHub
import io.ogwars.cloud.sdk.OgCloud
import io.ogwars.cloud.sdk.OgCloudInternalApi
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.endColor
import io.ogwars.cloud.vanilla.forwarding.HandshakeGate
import net.minecraft.commands.CommandSourceStack
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.ChatVisiblity
import net.minecraft.world.level.Level
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.UUID

/** What a loader adds to the shared mod: its version and its permission system. */
interface ModLoader {
    val integrationVersion: String

    /** Whether an event of the loader asks [VanillaNode.maySay] for each message, so the shared hook does not ask again. */
    val asksForChat: Boolean

    /** Whether the loader's permission system, or vanilla's operators without one, grants [node]. */
    fun permitted(
        player: ServerPlayer,
        node: String,
    ): Boolean
}

/**
 * Everything a Fabric or NeoForge server runs while it is up, connected to the gateway (D-0008, D-0262); the mixins
 * reach it through [VanillaHooks].
 */
class VanillaNode(
    private val server: MinecraftServer,
    private val loader: ModLoader,
    private val nanoTime: () -> Long = System::nanoTime,
) : VanillaHooks,
    AutoCloseable {
    private val pod = NodePod(NodeType.NODE_TYPE_BACKEND, loader.integrationVersion)
    val identity = pod.identity
    private val players = OnlinePlayers()
    private val ticks = TickWindow(nanoTime = nanoTime)
    private val guard = HookGuard(Clock.systemUTC()) { message, error -> log.warn(message, error) }

    // Only the server thread starts and ends ticks.
    private var tickStart = 0L
    private var tickCount = 0L
    private val tablist =
        TeamTablist(players, vanillaTeams(server), pod.texts, { runtime.visibility }) { runtime.permissions.rank(it) }
    private val curtain = VanillaCurtain()
    private val sight = Sight(players::online, ServerPlayer::getUUID, { runtime.visibility }, curtain)
    private val npcs = pod.npcHub(VanillaNpcPackets()) { runtime }
    private val places = VanillaPlaces(server, players)
    private val portalBlocks = VanillaPortalBlocks(server)
    private val portals = pod.portalHub(portalBlocks, places) { runtime }
    private val wands = PortalWands(portals, portalBlocks, pod.scheduler, Clock.systemUTC())
    private val portalClicks = VanillaPortalClicks(portals, wands, portalBlocks, pod.messages)
    private val tracker = VanillaTracker(players, npcs, portals, wands)
    val runtime: ServerRuntime =
        ServerRuntime(
            identity,
            VanillaPlatform(
                server,
                identity.serverId,
                players,
                tablist,
                npcs,
                portals,
                sight,
                places,
                ticks,
                ::permitted,
            ),
            pod.connection.queries,
            pod.messages,
            pod.texts,
            pod.scheduler,
            pod.connection.callbacks,
            // Clicks arrive on the server thread already; handlers from other threads go there too.
            HubRuntimeNpcs(npcs) { _, task -> server.onItsThread(task::run) },
            sessionOf = pod.connection::session,
        )
    private val hiding = VanillaHiding(runtime.visibility)
    private val chatFormat = ChatFormat(pod.messages, pod.texts)
    private val npcCommands =
        NpcCommands(npcs, pod.messages, pod.texts, identity.groupId, places, runtime::requestNpcChange)
    private val portalCommands =
        PortalCommands(
            portals,
            wands,
            pod.messages,
            identity.groupId,
            places,
            pod.connection.queries,
            ::giveWand,
            runtime::requestPortalChange,
        )
    private val commands =
        CommandTree(pod.messages, npcCommands.subcommands + portalCommands.subcommands, Message.INFO)

    override val gate: HandshakeGate =
        HandshakeGate(
            pod.forwardingTokens(),
            pod.messages.text(Message.KICK_LOGIN_FAILED).toMinecraft(),
            runtime::arriving,
            log::warn,
        )

    override val maxPlayers: Int get() = identity.maxPlayers

    /** Hooks the server, installs the SDK and connects; before it, the handshake mixin refuses every login. */
    @OptIn(OgCloudInternalApi::class)
    fun start() {
        (server as OgCloudServer).`ogcloud$hooks`(this)
        OgCloud.install(runtime.api)
        runtime.start()
        npcs.start()
        portals.start()
    }

    /** Runs `/ogcloud` for [source]. */
    fun command(
        source: CommandSourceStack,
        arguments: List<String>,
    ) = commands.execute(Sender(source), arguments)

    fun complete(
        source: CommandSourceStack,
        words: List<String>,
    ): List<String> = commands.complete(Sender(source), words)

    override fun tickStarted() {
        tickStart = nanoTime()
    }

    override fun tickEnded() {
        ticks.record((nanoTime() - tickStart) / NANOS_PER_MILLI)
        guard.run("the player tracker", tracker::tick)
        guard.run("hiding players", curtain::tick)
        if (++tickCount % SETTLE_TICKS == 0L) guard.run("the rank tablist", tablist::settle)
    }

    override fun joined(player: ServerPlayer) =
        guard.run("a join") {
            players.joined(player)
            sight.joined(player)
            runtime.joined(player.uuid)
            tablist.show(player)
            tracker.joined(player)
        }

    override fun respawned(player: ServerPlayer) =
        guard.run("a respawn") {
            players.joined(player)
            if (runtime.visibility.isHidden(player.uuid)) curtain.conceal(player, true)
            tracker.respawned(player)
        }

    override fun teleported(player: ServerPlayer) = guard.run("a teleport") { tracker.teleported(player) }

    override fun left(player: ServerPlayer) =
        guard.run("a quit") {
            runtime.left(player.uuid)
            tablist.remove(player)
            tracker.left(player)
            players.left(player)
            sight.forget(player.uuid)
            hiding.left(player)
        }

    override fun npcClicked(
        player: ServerPlayer,
        entityId: Int,
        rightClick: Boolean,
    ) = guard.run("a click") { npcs.clicked(player.uuid, entityId, rightClick) }

    override fun used(
        player: ServerPlayer,
        hand: InteractionHand,
    ): Boolean = guard.ask("a click", false) { portalClicks.used(player, hand) }

    override fun struck(player: ServerPlayer): Boolean = guard.ask("a click", false) { portalClicks.struck(player) }

    override fun swung(player: ServerPlayer) = guard.run("a click") { portalClicks.swung(player) }

    override fun movesPlayers(
        level: Level,
        at: BlockPos,
    ): Boolean =
        guard.ask("a portal block", false) { portals.fills(WorldNames.of(level), BlockPosition(at.x, at.y, at.z)) }

    private fun giveWand(player: UUID) = server.onItsThread { players[player]?.let(portalClicks::give) }

    fun maySay(
        player: ServerPlayer,
        text: String,
    ): Boolean = guard.ask("a chat message", true) { allowed(player, runtime.writing.said(player.uuid, text)) }

    override fun mayBroadcast(
        player: ServerPlayer,
        text: String,
    ): Boolean = loader.asksForChat || maySay(player, text)

    override fun mayRun(
        player: ServerPlayer,
        command: String,
    ): Boolean = guard.ask("a command", true) { allowed(player, runtime.writing.ran(player.uuid, command)) }

    override fun mayWrite(
        player: ServerPlayer,
        parts: List<String>,
    ): Boolean = guard.ask("a written text", true) { allowed(player, runtime.writing.wrote(player.uuid, parts)) }

    override fun toNobody(
        player: ServerPlayer,
        command: String,
    ): String? = guard.ask("a whisper", null) { runtime.toNobody(player.uuid, command) }

    private fun allowed(
        player: ServerPlayer,
        refusal: RichText?,
    ): Boolean {
        refusal?.let { player.sendSystemMessage(it.toMinecraft()) }
        return refusal == null
    }

    override fun hides(player: ServerPlayer): Boolean =
        guard.ask("a hidden player", false) { runtime.visibility.isHidden(player.uuid) }

    override fun sees(
        viewer: ServerPlayer?,
        player: ServerPlayer,
    ): Boolean =
        guard.ask("a hidden player", true) { viewer == null || runtime.visibility.sees(viewer.uuid, player.uuid) }

    override fun admitsPastLimit(player: UUID): Boolean =
        guard.ask("a full server", false) { runtime.admitsPastLimit(player) }

    override fun mayTell(message: Component): Boolean =
        guard.ask("an announcement", true) { hiding.namesNobody(message) }

    override fun withoutHidden(
        viewer: ServerPlayer,
        packet: Packet<*>,
    ): Packet<*> = guard.ask("the tablist", packet) { hiding.filtered(viewer, packet) }

    /** The rank's head, then the message as typed in the head's end colour, as on Paper. */
    override fun chat(
        player: ServerPlayer,
        message: Component,
    ): Boolean = guard.ask("a chat line", false) { rankChat(player, message) }

    // False leaves the line to vanilla's broadcast.
    private fun rankChat(
        player: ServerPlayer,
        message: Component,
    ): Boolean {
        if (!runtime.network.settings.permissionSystemEnabled) return false
        val head = chatFormat.head(runtime.permissions.rank(player.uuid), players.name(player))
        val color = head.endColor()?.toMinecraft()
        val line =
            head.toMinecraft().append(
                message.copy().withStyle {
                    if (it.color ==
                        null
                    ) {
                        it.withColor(color)
                    } else {
                        it
                    }
                },
            )
        server.sendSystemMessage(line)
        // A system message ignores the setting by which a player hides others' chat, so it is asked here.
        server.playerList.players
            .filter { it.chatVisibility == ChatVisiblity.FULL }
            .forEach { it.sendSystemMessage(line) }
        return true
    }

    /** On the server thread, before the server saves its worlds a last time. */
    fun stopping() = runtime.stopping()

    @OptIn(OgCloudInternalApi::class)
    override fun close() {
        OgCloud.install(null)
        runtime.close()
        pod.close()
    }

    private fun hasPermission(
        player: UUID,
        node: String,
    ): Boolean = players[player]?.let { permitted(it, node) } ?: false

    /** Whether OgCloud's rank grants [node]; loaders answer their permission systems' checks with it. */
    fun grants(
        player: UUID,
        node: String,
    ): Boolean =
        runtime.permissions.decide(player, node, runtime.network.settings.permissionSystemEnabled) == Decision.ALLOW

    // As on Paper, OgCloud only grants: whatever decided before, here the loader, keeps the rest.
    private fun permitted(
        player: ServerPlayer,
        node: String,
    ): Boolean = grants(player.uuid, node) || loader.permitted(player, node)

    private inner class Sender(
        private val source: CommandSourceStack,
    ) : CommandSender {
        override val player: UUID? = source.player?.uuid

        // The console holds every node.
        override fun hasPermission(node: String) = player?.let { hasPermission(it, node) } ?: true

        override fun reply(text: RichText) = source.sendSystemMessage(text.toMinecraft())
    }

    companion object {
        private const val NANOS_PER_MILLI = 1_000_000.0

        // A second.
        private const val SETTLE_TICKS = 20L

        // Both loaders log through the SLF4J Minecraft ships.
        private val log = LoggerFactory.getLogger("OgCloud")

        /** Starts OgCloud; without it the server would take any forwarded login unchecked, so it stops instead (D-0065). */
        fun startOrStop(
            server: MinecraftServer,
            loader: ModLoader,
        ): VanillaNode =
            try {
                VanillaNode(server, loader).also {
                    it.start()
                    log.info("OgCloud is running, version {}", loader.integrationVersion)
                }
            } catch (e: Exception) {
                log.error("OgCloud could not start, so the server stops instead of taking unchecked logins", e)
                server.halt(false)
                throw e
            }
    }
}
