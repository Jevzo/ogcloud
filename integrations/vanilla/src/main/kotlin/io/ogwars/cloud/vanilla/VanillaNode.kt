package io.ogwars.cloud.vanilla

import io.ogwars.cloud.contracts.PodEnv
import io.ogwars.cloud.contracts.events.v1.NodeType
import io.ogwars.cloud.node.core.command.CommandSender
import io.ogwars.cloud.node.core.command.CommandTree
import io.ogwars.cloud.node.core.format.ChatFormat
import io.ogwars.cloud.node.core.format.TeamTablist
import io.ogwars.cloud.node.core.forwarding.ForwardingTokens
import io.ogwars.cloud.node.core.permission.Decision
import io.ogwars.cloud.node.core.runtime.NodePod
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import io.ogwars.cloud.node.core.runtime.TickWindow
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.npc.HubRuntimeNpcs
import io.ogwars.cloud.npc.NpcCommands
import io.ogwars.cloud.npc.npcHub
import io.ogwars.cloud.sdk.OgCloud
import io.ogwars.cloud.sdk.OgCloudInternalApi
import io.ogwars.cloud.text.RichText
import io.ogwars.cloud.text.endColor
import io.ogwars.cloud.vanilla.forwarding.HandshakeGate
import net.minecraft.commands.CommandSourceStack
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.ChatVisiblity
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.time.Clock
import java.util.UUID

/** What a loader adds to the shared mod: its version and its permission system. */
interface ModLoader {
    val integrationVersion: String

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
) : VanillaHooks,
    AutoCloseable {
    private val pod = NodePod(NodeType.NODE_TYPE_BACKEND, loader.integrationVersion)
    val identity = pod.identity
    private val players = OnlinePlayers()
    private val ticks = TickWindow()
    private val guard = HookGuard { message, error -> log.warn(message, error) }

    // Only the server thread starts and ends ticks.
    private var tickStart = 0L
    private var tickCount = 0L
    private val tablist = TeamTablist(players, vanillaTeams(server), pod.texts) { runtime.permissions.rank(it) }
    private val npcs = pod.npcHub(VanillaNpcPackets()) { runtime }
    private val npcTracker = VanillaNpcTracker(server, players, npcs)
    val runtime: ServerRuntime =
        ServerRuntime(
            identity,
            VanillaPlatform(server, identity.serverId, players, tablist, npcs, ticks, ::permitted),
            pod.connection.queries,
            pod.messages,
            pod.texts,
            pod.scheduler,
            pod.connection.callbacks,
            // Clicks arrive on the server thread already; handlers from other threads go there too.
            HubRuntimeNpcs(npcs) { _, task -> server.execute(task) },
            pod.connection::session,
        )
    private val chatFormat = ChatFormat(pod.messages, pod.texts)
    private val commands =
        CommandTree(
            pod.messages,
            NpcCommands(
                npcs,
                pod.messages,
                pod.texts,
                identity.groupId,
                npcTracker,
                runtime::requestNpcChange,
            ).subcommands,
            Message.INFO,
        )

    override val gate: HandshakeGate =
        HandshakeGate(
            ForwardingTokens(
                Path.of(
                    pod.environment[PodEnv.FORWARDING_TOKENS_FILE]
                        ?: throw IllegalStateException("${PodEnv.FORWARDING_TOKENS_FILE} is not set"),
                ),
                Clock.systemUTC(),
            ),
            pod.messages.text(Message.KICK_LOGIN_FAILED).toMinecraft(),
        ) { log.warn(it) }

    override val maxPlayers: Int get() = identity.maxPlayers

    /** Hooks the server, installs the SDK and connects; before it, the handshake mixin refuses every login. */
    @OptIn(OgCloudInternalApi::class)
    fun start() {
        (server as OgCloudServer).`ogcloud$hooks`(this)
        OgCloud.install(runtime.api)
        runtime.start()
        npcs.start()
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
        tickStart = System.nanoTime()
    }

    override fun tickEnded() {
        ticks.record((System.nanoTime() - tickStart) / NANOS_PER_MILLI)
        guard.run("the NPC tracker", npcTracker::tick)
        if (++tickCount % SETTLE_TICKS == 0L) guard.run("the rank tablist", tablist::settle)
    }

    override fun joined(player: ServerPlayer) =
        guard.run("a join") {
            players.joined(player)
            runtime.joined(player.uuid)
            tablist.show(player)
            npcTracker.joined(player)
        }

    override fun respawned(player: ServerPlayer) =
        guard.run("a respawn") {
            players.joined(player)
            npcTracker.respawned(player)
        }

    override fun left(player: ServerPlayer) =
        guard.run("a quit") {
            runtime.left(player.uuid)
            tablist.remove(player)
            npcTracker.left(player)
            players.left(player)
        }

    override fun npcClicked(
        player: ServerPlayer,
        entityId: Int,
        rightClick: Boolean,
    ) = guard.run("a click") { npcs.clicked(player.uuid, entityId, rightClick) }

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
