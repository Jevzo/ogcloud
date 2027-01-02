package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.GameState
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.NodeBroadcast
import io.ogwars.cloud.contracts.events.v1.PermissionGroupUpdated
import io.ogwars.cloud.contracts.events.v1.ServerLifecycleChanged
import io.ogwars.cloud.contracts.node.v1.Delivery
import io.ogwars.cloud.contracts.node.v1.Heartbeat
import io.ogwars.cloud.contracts.node.v1.LiveChannelDelivery
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.contracts.node.v1.Welcome
import io.ogwars.cloud.node.client.DeliveryOutcome
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.client.SessionListener
import io.ogwars.cloud.node.core.moderation.ChatRules
import io.ogwars.cloud.node.core.moderation.MuteGuard
import io.ogwars.cloud.node.core.moderation.PunishmentTexts
import io.ogwars.cloud.node.core.moderation.TypedCommand
import io.ogwars.cloud.node.core.moderation.WritingGuard
import io.ogwars.cloud.node.core.permission.PermissionCache
import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.sdk.LiveChannelHub
import io.ogwars.cloud.node.core.sdk.PluginPlayers
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.Visibility
import io.ogwars.cloud.sdk.OgCloudNode
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * node-core's side of a server or proxy: the gateway session and what it learned (settings, groups, ranks), the
 * heartbeat, deliveries and the SDK. Platform adapters create [ProxyRuntime] or [ServerRuntime] and call [start].
 * Plugin callbacks of the SDK run on [callbacks].
 */
abstract class NodeRuntime(
    val identity: NodeIdentity,
    private val platform: NodePlatform,
    val queries: NodeQueries,
    val messages: Messages,
    val texts: StoredTexts,
    private val scheduler: ScheduledExecutorService,
    protected val callbacks: Executor,
    protected val clock: Clock,
    nanoTime: () -> Long,
    sessionOf: (SessionListener) -> NodeSession,
) : AutoCloseable {
    protected val log: System.Logger = System.getLogger(javaClass.name)
    val network = NetworkState()
    val permissions = PermissionCache(queries, clock)
    protected val punishments = PunishmentTexts(messages, texts, network, clock)

    /** What muted players may not write here (D-0364). */
    val mutes = MuteGuard(permissions, network, punishments, clock)

    /** Who hides here, and who sees them all the same (D-0363). */
    val visibility = Visibility(permissions)
    protected val session: NodeSession = sessionOf(Listener())

    /** A server holds all its players write against them, a proxy only what plugins ask about (D-0387). */
    protected val chatRules =
        ChatRules(queries, messages, nanoTime) { held ->
            session.send(SessionRequest.newBuilder().setHeldMessage(held).build())
        }

    /** Asked before anybody else gets to read what a player writes here. */
    val writing = WritingGuard(mutes, chatRules, permissions, network)
    internal val live = LiveChannelHub(session, callbacks)

    /** Completes on the first Welcome; the SDK's onReady waits for it. */
    protected val ready = CompletableFuture<Unit>()
    private val tasks = mutableListOf<ScheduledFuture<*>>()

    /** The SDK for this node's plugins. */
    abstract val api: OgCloudNode

    fun start() {
        session.start()
        every(HEARTBEAT, "heartbeat", task = ::heartbeat)
        every(ARRIVAL_RETRY, "arrivals' rank retry") { permissions.reloadArrivals().whenComplete(::retried) }
        every(RANK_RETRY, "rank retry") { permissions.reloadPending().whenComplete(::retried) }
        every(RANK_REFRESH, "rank refresh") { permissions.reloadAll().whenComplete(::reloaded) }
        every(RULES_UPKEEP, "chat rules upkeep") {
            chatRules.upkeep(platform.onlinePlayers().mapTo(HashSet(), OnlinePlayer::uuid))
        }
        startTasks()
    }

    override fun close() {
        tasks.forEach { it.cancel(false) }
        session.close()
    }

    /**
     * [command] addressed to nobody, if [player] whispers with it to somebody they cannot see: the server then answers in
     * its own words, as for any player who is not here (D-0363).
     */
    fun toNobody(
        player: UUID,
        command: String,
    ): String? {
        val (label, recipient, message) = WHISPER.matchEntire(command)?.destructured ?: return null
        // Other plugins ask the server whom a player sees.
        if (!TypedCommand(label).isMinecraftsWhisper) return null
        val unseen = platform.onlinePlayers().any { it.isCalled(recipient) && !visibility.sees(player, it.uuid) }
        return if (unseen) "$label$NOBODY$message" else null
    }

    /** Minecraft takes a player's id in place of the name, and both in quotes. */
    private fun OnlinePlayer.isCalled(typed: String): Boolean {
        val given = typed.trim('"', '\'')
        return name.equals(given, ignoreCase = true) || uuid == runCatching { UUID.fromString(given) }.getOrNull()
    }

    /** Whom players know to be here; hidden moderators count nowhere. */
    protected fun visiblePlayers(): List<OnlinePlayer> =
        platform.onlinePlayers().filterNot { visibility.isHidden(it.uuid) }

    internal fun pluginPlayers() =
        PluginPlayers(
            permissions,
            mutes,
            writing,
            { player -> platform.onlinePlayers().any { it.uuid == player } },
            { player, text -> platform.message(player, text) },
        )

    /** A joined player's rank: the proxy passes the profile its login returned, a backend loads it. */
    protected fun loadRank(
        player: UUID,
        profile: PlayerProfile? = null,
    ): CompletableFuture<Rank?> =
        permissions.load(player, profile).whenComplete { rank, error ->
            when {
                error != null -> {
                    log.log(
                        System.Logger.Level.WARNING,
                        "Could not load the rank of $player; retrying",
                        error,
                    )
                }

                rank == null -> {
                    log.log(System.Logger.Level.WARNING, "$player has no rank yet; retrying")
                }

                else -> {
                    ranksChanged(setOf(player))
                }
            }
        }

    /** These players' ranks, or what they may not do, were loaded or changed. */
    protected open fun ranksChanged(players: Set<UUID>) = platform.ranksChanged(players)

    /** Runs [task] every [interval]; a failure is logged and the next run still happens. */
    protected fun every(
        interval: Duration,
        name: String,
        on: ScheduledExecutorService = scheduler,
        task: () -> Unit,
    ) {
        val guarded =
            Runnable { runCatching(task).onFailure { log.log(System.Logger.Level.WARNING, "The $name failed", it) } }
        tasks += on.scheduleAtFixedRate(guarded, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** The state of the game a backend runs; every heartbeat carries it (D-0326). */
    protected open val gameState: GameState get() = GameState.GAME_STATE_UNSPECIFIED

    protected open fun startTasks() = Unit

    protected abstract fun welcomed(welcome: Welcome)

    protected open fun lifecycle(event: ServerLifecycleChanged) = Unit

    /** [before] is what the node held until now. */
    protected open fun settingsChanged(before: NetworkSettingsUpdated) = platform.settingsChanged(network.settings)

    protected open fun groupChanged(groupId: String) = Unit

    protected open fun permissionGroupChanged(update: PermissionGroupUpdated) = Unit

    protected open fun npcsChanged() = Unit

    protected open fun portalsChanged() = Unit

    /** A case was opened or changed (D-0363); only proxies hear of it. */
    protected open fun caseChanged(change: CaseChanged) = Unit

    /** Deliveries only some node types get: transfers, link codes and moderators' answers go to proxies (D-0116). */
    protected open fun deliverOther(delivery: Delivery): CompletableFuture<DeliveryOutcome> =
        CompletableFuture.completedFuture(DeliveryOutcome(false, "not for ${identity.groupType}"))

    /** Whatever failed before a retry was logged then. */
    private fun retried(
        players: Set<UUID>?,
        error: Throwable?,
    ) {
        if (error == null) reloaded(players, null) else log.log(System.Logger.Level.DEBUG, "Ranks still missing", error)
    }

    private fun reloaded(
        players: Set<UUID>?,
        error: Throwable?,
    ) {
        if (error != null) {
            log.log(System.Logger.Level.WARNING, "Could not reload ranks", error)
        } else if (!players.isNullOrEmpty()) {
            ranksChanged(players)
        }
    }

    private fun heartbeat() {
        if (!platform.takesPlayers()) return
        val sample = platform.sample()
        val heartbeat =
            Heartbeat
                .newBuilder()
                .setPlayers(visiblePlayers().size)
                .setMaxPlayers(identity.maxPlayers)
                .setTps(sample.tps)
                .setMspt(sample.mspt)
                .setMemoryUsedBytes(sample.memoryUsedBytes)
                .setMemoryMaxBytes(sample.memoryMaxBytes)
                .setGameState(gameState)
        session.send(SessionRequest.newBuilder().setHeartbeat(heartbeat).build())
    }

    private fun broadcast(event: NodeBroadcast) {
        when (event.updateCase) {
            NodeBroadcast.UpdateCase.NETWORK_SETTINGS -> {
                val before = network.settings
                if (network.update(event.networkSettings)) settingsChanged(before)
            }

            NodeBroadcast.UpdateCase.GROUP -> {
                if (network.update(event.group)) groupChanged(event.group.groupId)
            }

            NodeBroadcast.UpdateCase.PERMISSION_GROUP -> {
                permissions.refresh(event.permissionGroup).whenComplete(::reloaded)
                permissionGroupChanged(event.permissionGroup)
            }

            NodeBroadcast.UpdateCase.PLAYER_PERMISSIONS -> {
                val player = UUID.fromString(event.playerPermissions.playerUuid)
                permissions.refresh(event.playerPermissions).whenComplete { rank, error ->
                    reloaded(setOfNotNull(player.takeIf { rank != null }), error)
                }
            }

            NodeBroadcast.UpdateCase.NPC -> {
                npcsChanged()
            }

            NodeBroadcast.UpdateCase.PORTALS -> {
                portalsChanged()
            }

            NodeBroadcast.UpdateCase.CHAT_RULES -> {
                chatRules.refresh()
            }

            NodeBroadcast.UpdateCase.UPDATE_NOT_SET, null -> {
                log.log(System.Logger.Level.DEBUG, "Ignoring an empty broadcast about {0}", event.subjectId)
            }
        }
    }

    private fun deliver(delivery: Delivery): CompletableFuture<DeliveryOutcome> =
        when (delivery.actionCase) {
            Delivery.ActionCase.COMMAND -> {
                platform
                    .runConsoleCommand(delivery.command.command)
                    .thenApply { known -> DeliveryOutcome(known, if (known) "" else "unknown command") }
            }

            else -> {
                deliverOther(delivery)
            }
        }

    private inner class Listener : SessionListener {
        override fun welcomed(welcome: Welcome) {
            val before = network.settings
            network.update(welcome.networkSettings)
            this@NodeRuntime.welcomed(welcome)
            // The gateway does not replay what changed before a session opened.
            chatRules.refresh()
            settingsChanged(before)
            // A reconnect may have missed rank broadcasts, and the gateway replays none.
            if (!ready.complete(Unit)) permissions.reloadAll().whenComplete(::reloaded)
        }

        override fun lifecycle(event: ServerLifecycleChanged) = this@NodeRuntime.lifecycle(event)

        override fun broadcast(event: NodeBroadcast) = this@NodeRuntime.broadcast(event)

        override fun deliver(delivery: Delivery) = this@NodeRuntime.deliver(delivery)

        override fun caseChanged(change: CaseChanged) = this@NodeRuntime.caseChanged(change)

        override fun liveMessage(message: LiveChannelDelivery) = live.deliver(message)

        override fun disconnected(cause: Throwable?) {
            log.log(System.Logger.Level.INFO, "Lost the gateway session; reconnecting")
        }
    }

    private companion object {
        /** The command, whom to and what; without a message the server explains the command, whoever is named. */
        val WHISPER = Regex("""(/?\s*\S+\s+)(\S+)(\s+\S.*)""")

        /** What no player can be called, and every server takes as a name. */
        const val NOBODY = "-"
        val HEARTBEAT: Duration = Duration.ofSeconds(5)

        /** A player's session names their new server a moment after they came. */
        val ARRIVAL_RETRY: Duration = Duration.ofSeconds(1)

        /** Often, since a mute counts only once it is known (D-0364). */
        val RANK_RETRY: Duration = Duration.ofSeconds(5)
        val RANK_REFRESH: Duration = Duration.ofMinutes(5)
        val RULES_UPKEEP: Duration = Duration.ofSeconds(30)
    }
}
