package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.contracts.events.v1.AdminOutcome
import io.ogwars.cloud.contracts.events.v1.CaseChanged
import io.ogwars.cloud.contracts.events.v1.GroupType
import io.ogwars.cloud.contracts.events.v1.HiddenArrival
import io.ogwars.cloud.contracts.events.v1.NetworkSettingsUpdated
import io.ogwars.cloud.contracts.events.v1.PermissionGroupUpdated
import io.ogwars.cloud.contracts.events.v1.PlayerConnected
import io.ogwars.cloud.contracts.events.v1.PlayerDisconnected
import io.ogwars.cloud.contracts.events.v1.PlayerSwitched
import io.ogwars.cloud.contracts.events.v1.Punishment
import io.ogwars.cloud.contracts.events.v1.RoutingStrategy
import io.ogwars.cloud.contracts.events.v1.ServerLifecycleChanged
import io.ogwars.cloud.contracts.events.v1.SnapshotPlayer
import io.ogwars.cloud.contracts.events.v1.TransferRequested
import io.ogwars.cloud.contracts.node.v1.Delivery
import io.ogwars.cloud.contracts.node.v1.GroupInfo
import io.ogwars.cloud.contracts.node.v1.PlayerActivityReport
import io.ogwars.cloud.contracts.node.v1.PlayerSnapshot
import io.ogwars.cloud.contracts.node.v1.ResolveLoginRequest
import io.ogwars.cloud.contracts.node.v1.ServerInfo
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.contracts.node.v1.Welcome
import io.ogwars.cloud.node.client.DeliveryOutcome
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.client.SessionListener
import io.ogwars.cloud.node.core.command.CaseCommands
import io.ogwars.cloud.node.core.command.ChatNote
import io.ogwars.cloud.node.core.command.CommandTree
import io.ogwars.cloud.node.core.command.ModerationCommands
import io.ogwars.cloud.node.core.command.ProxyCommands
import io.ogwars.cloud.node.core.command.ReportCommand
import io.ogwars.cloud.node.core.moderation.ChatWatch
import io.ogwars.cloud.node.core.moderation.runsAt
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.routing.Destination
import io.ogwars.cloud.node.core.routing.Route
import io.ogwars.cloud.node.core.routing.Router
import io.ogwars.cloud.node.core.sdk.ProxyApi
import io.ogwars.cloud.node.core.state.Backend
import io.ogwars.cloud.node.core.state.ServerDirectory
import io.ogwars.cloud.node.core.text.ChatAction
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.node.core.visibility.HiddenLogin
import io.ogwars.cloud.sdk.OgCloudProxy
import io.ogwars.cloud.text.RichText
import com.google.protobuf.ByteString
import java.net.InetAddress
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Whether a joining player may log in, and with what message they are turned away. */
sealed interface LoginDecision {
    data object Allowed : LoginDecision

    data class Denied(
        val message: RichText,
    ) : LoginDecision
}

/**
 * A Velocity proxy's runtime: the backend directory and routing, logins, player activity and snapshots (D-0130),
 * transfers and link codes, maintenance enforcement and admin notifications, as v1's proxy did.
 */
class ProxyRuntime(
    identity: NodeIdentity,
    private val platform: ProxyPlatform,
    queries: NodeQueries,
    messages: Messages,
    texts: StoredTexts,
    scheduler: ScheduledExecutorService,
    callbacks: Executor,
    clock: Clock,
    nanoTime: () -> Long = System::nanoTime,
    sessionOf: (SessionListener) -> NodeSession,
) : NodeRuntime(identity, platform, queries, messages, texts, scheduler, callbacks, clock, nanoTime, sessionOf) {
    val directory = ServerDirectory(platform)
    val router = Router(directory, network)
    override val api: OgCloudProxy =
        ProxyApi(identity, queries, session, messages, live, ready, callbacks, pluginPlayers())

    // The other proxies' players per backend: the network's count from the backends' heartbeats (D-0142), less this
    // proxy's own players there at the time, which it counts live instead (D-0176).
    @Volatile
    private var otherProxies: Map<String, Int> = emptyMap()

    /** This proxy's name, its id until the gateway has named it. */
    @Volatile
    var displayName: String = identity.serverId
        private set

    // For tab completion alone.
    private val permissionGroups = ConcurrentHashMap.newKeySet<String>()

    // The other proxies' players when the servers were last read.
    @Volatile
    private var playersElsewhere = 0

    // Groups whose maintenance this proxy enforced already, so one that began while it had no session is noticed.
    private val closedGroups = ConcurrentHashMap.newKeySet<String>()

    // Players who reached a server since they joined.
    private val settled = ConcurrentHashMap.newKeySet<UUID>()

    // Players this proxy sent to a backend they have not reached yet, so a burst of logins or a whole server's
    // transfer spreads instead of filling one backend past its limit.
    private val enRoute = ConcurrentHashMap<UUID, EnRoute>()
    private val fullSince = ConcurrentHashMap<String, Instant>()

    // The backends that broke off on a player, one after another; forgotten a while after the last one.
    private val failures = ConcurrentHashMap<UUID, Failures>()

    // The mute each player here was told of, if any, so they hear of a new one and of its end only once.
    private val toldMutes = ConcurrentHashMap<UUID, Optional<Punishment>>()
    private val routing = ReentrantLock()
    private val refreshFailing = AtomicBoolean()

    // The server each hidden moderator is on their way to, and beside whom they want to stand there (D-0363).
    private val besides = ConcurrentHashMap<UUID, Pair<String, UUID>>()

    private data class EnRoute(
        val backendId: String,
        val since: Instant,
    )

    private data class Failures(
        val backendIds: Set<String>,
        val last: Instant,
    )

    private val cases =
        CaseCommands(messages, queries, session, visibility, ::seenBy, platform::hasPermission)

    private val moderation = ModerationCommands(messages, punishments, queries, cases, session, ::seenBy, clock)

    /** What players write, for the adapter to tell (D-0365). */
    val chat =
        ChatWatch(mutes, network, clock) { lines ->
            session.send(SessionRequest.newBuilder().setChat(lines).build())
        }

    /** `/report`, for the adapter to register. */
    val reports = ReportCommand(messages, session, network, chat, ::seenBy)

    /** `/ogcloud`, for the adapter to register. */
    val commands =
        CommandTree(
            messages,
            ProxyCommands(
                messages,
                texts,
                queries,
                session,
                network,
                directory,
                ::seenBy,
                visibility::isTeam,
                { permissionGroups },
                clock,
            ).subcommands + moderation.subcommands + cases.subcommands,
            Message.INFO,
        )

    /** This proxy's players as [viewer] knows them; the console, null, knows everybody. */
    private fun seenBy(viewer: UUID?): List<OnlinePlayer> =
        platform.onlinePlayers().filter { viewer == null || visibility.sees(viewer, it.uuid) }

    /** Everybody online on the network, this proxy's players counted live. */
    val networkPlayers: Int get() = playersElsewhere + visiblePlayers().size

    /**
     * Refuses players while this proxy is full (D-0134), else asks the controller and loads the rank. With the
     * permission system off the controller cannot see the bypass, so [bypass] asks the proxy's permission plugin. Only
     * this proxy knows its own group's maintenance; with the permission system on, the bypass comes with the rank.
     */
    fun login(
        player: UUID,
        name: String,
        address: InetAddress?,
        bypass: () -> Boolean,
    ): CompletableFuture<LoginDecision> {
        // A player who logs in again takes over their own place.
        if (visiblePlayers().count { it.uuid != player } >= identity.maxPlayers) {
            return CompletableFuture.completedFuture(LoginDecision.Denied(messages.text(Message.KICK_PROXY_FULL)))
        }
        val settings = network.settings
        if (settings.maintenance && !settings.permissionSystemEnabled && !bypass()) {
            return CompletableFuture.completedFuture(LoginDecision.Denied(texts.parse(settings.maintenanceKickMessage)))
        }
        val request =
            ResolveLoginRequest
                .newBuilder()
                .setPlayerUuid(player.toString())
                .setPlayerName(name)
                .apply { address?.let { setClientAddress(ByteString.copyFrom(it.address)) } }
                .build()
        return queries
            .resolveLogin(request)
            .thenCompose { response ->
                if (response.allowed) {
                    loadRank(player, response.profile).thenApply { admit(bypass) }
                } else {
                    val banned = response.takeIf { it.hasBan() }?.let { punishments.of(it.ban, name) }
                    val message = banned ?: texts.parse(response.kickMessage)
                    CompletableFuture.completedFuture(LoginDecision.Denied(message))
                }
            }.exceptionally { error ->
                log.log(System.Logger.Level.WARNING, "The login of $name ($player) failed", error)
                LoginDecision.Denied(messages.text(Message.KICK_LOGIN_FAILED))
            }
    }

    private fun admit(bypass: () -> Boolean): LoginDecision {
        if (!network.inMaintenance(identity.groupId) || bypass()) return LoginDecision.Allowed
        return LoginDecision.Denied(messages.text(Message.KICK_GROUP_MAINTENANCE))
    }

    /** The first backend for a player who just logged in. */
    fun initialServer(player: UUID): Route =
        sending(player, stranded = true) { full, players -> router.initial(bypass(player), full, players) }

    /**
     * Where a player goes whom [backendId] turned away as full while they had no server left: to another one of its
     * group, or else to the default group (D-0325). The backend counts as full for a while, since its heartbeat may still
     * show room (D-0142).
     */
    fun refused(
        player: UUID,
        backendId: String,
    ): Route {
        fullSince[backendId] = clock.instant()
        val sameGroup =
            directory[backendId]?.let { backend ->
                sending(player, stranded = true) { full, players ->
                    router.instead(backend, bypass(player), full, players)
                }
            }
        return sameGroup as? Route.To ?: initialServer(player)
    }

    /**
     * Another default-group backend for a player whose connection to [backendId] broke, as when it stops. The proxy
     * hears of a lost server only later, so every backend that failed this player is left out for them alone while they
     * keep failing, or two dead ones would bounce them between each other.
     */
    fun failed(
        player: UUID,
        backendId: String,
    ): Route {
        val now = clock.instant()
        failures.values.removeIf { it.last < now.minus(EN_ROUTE) }
        val failed = failures[player]?.backendIds.orEmpty() + backendId
        failures[player] = Failures(failed, now)
        return sending(player, stranded = true) { full, players ->
            router.initial(bypass(player), full + failed, players)
        }
    }

    /** Whether the player was on a server before, so one that refuses them now ended a move, not their login. */
    fun isMoving(player: UUID): Boolean = player in settled

    /** Whether the player may enter the backend: a group in maintenance takes only those with the bypass (D-0325). */
    fun mayEnter(
        player: UUID,
        backendId: String,
    ): Boolean = directory[backendId]?.let { !isClosedTo(player, it.groupId) } ?: true

    /** What [backendId] has to know of a player who is about to go there, if they hide (D-0363). */
    fun hiddenLogin(
        player: UUID,
        backendId: String,
    ): HiddenLogin? =
        visibility.hiddenSince(player)?.let { since ->
            HiddenLogin(since, besides[player]?.takeIf { it.first == backendId }?.second)
        }

    fun joined(
        player: UUID,
        name: String,
    ) {
        // Left over from an older connection that this one replaced.
        settled.remove(player)
        report(player) { setConnected(PlayerConnected.newBuilder().setPlayerName(name)) }
        // Maintenance or a ban that began during the login found nobody here to disconnect.
        (maintenanceKick()?.takeUnless { bypass(player) } ?: banKick(player))?.let { platform.kick(player, it) }
    }

    /** What players without the bypass read while the network or this proxy's group is closed; null while it is open. */
    private fun maintenanceKick(): RichText? =
        when {
            network.settings.maintenance -> texts.parse(network.settings.maintenanceKickMessage)
            network.inMaintenance(identity.groupId) -> messages.text(Message.KICK_GROUP_MAINTENANCE)
            else -> null
        }

    /** What a player reads whose ban runs. */
    private fun banKick(player: UUID): RichText? =
        permissions
            .rank(player)
            ?.profile
            ?.takeIf { it.hasBan() && it.ban.runsAt(clock.instant()) }
            ?.let { punishments.of(it.ban, it.playerName) }

    fun switched(
        player: UUID,
        from: String?,
        to: String,
    ) {
        settled.add(player)
        report(player) { setSwitched(PlayerSwitched.newBuilder().setFromServerId(from.orEmpty()).setToServerId(to)) }
    }

    /** The player is on [backendId] now, whose group may have closed while they were on their way (D-0325). */
    fun arrived(
        player: UUID,
        backendId: String,
    ) {
        if (!mayEnter(player, backendId)) directory[backendId]?.let { moveOut(player, it.groupId) }
    }

    /**
     * The player's connection ended, or their login did before it completed: the controller may have opened a session
     * for it already.
     */
    fun left(player: UUID) {
        settled.remove(player)
        enRoute.remove(player)
        failures.remove(player)
        permissions.unload(player)
        chatRules.forget(player)
        visibility.forget(player)
        toldMutes.remove(player)
        report(player) { setDisconnected(PlayerDisconnected.getDefaultInstance()) }
    }

    /** Routes a transferred player (admin, API or SDK); maintenance for transfers is enforced here, not by the gateway. */
    fun route(
        player: UUID,
        destination: Destination,
    ): Route = sending(player) { full, players -> router.route(destination, bypass(player), full, players) }

    /** `/hub`: brings a player to the default group from wherever they are (D-0362). */
    fun toDefaultGroup(player: UUID) {
        val here = platform.onlinePlayers().firstOrNull { it.uuid == player } ?: return
        val group = network.settings.defaultGroupId
        if (here.serverId?.let { directory[it] }?.groupId == group) {
            platform.message(player, messages.text(Message.HUB_THERE))
        } else {
            move(listOf(here), Destination.Group(group)).whenComplete { _, error ->
                error?.let { log.log(System.Logger.Level.WARNING, "Bringing $player to the default group failed", it) }
            }
        }
    }

    override fun startTasks() {
        every(SNAPSHOT, "player snapshot", task = ::snapshot)
        every(CHAT, "chat watch", task = chat::flush)
        every(SERVERS, "server refresh", task = ::refreshServers)
        every(TEMPLATES, "punishment template refresh", task = moderation::refreshTemplates)
    }

    override fun ranksChanged(players: Set<UUID>) {
        super.ranksChanged(players)
        players.forEach { player ->
            banKick(player)?.let { platform.kick(player, it) }
            tellOfMute(player)
        }
    }

    /** Whoever is muted while they play reads it at once, and hears when somebody lifts it; one joining does not. */
    private fun tellOfMute(player: UUID) {
        val now = clock.instant()
        val profile = permissions.rank(player)?.profile ?: return
        val mute = profile.takeIf { it.hasMute() && it.mute.runsAt(now) }?.mute
        val told = toldMutes.put(player, Optional.ofNullable(mute)) ?: return
        val before = told.orElse(null)
        when {
            mute?.number == before?.number -> Unit
            mute != null -> platform.message(player, punishments.of(mute, profile.playerName))
            before?.runsAt(now) == true -> platform.message(player, messages.text(Message.PUNISHMENT_MUTE_OVER))
        }
    }

    override fun welcomed(welcome: Welcome) {
        network.resetGroups(
            welcome.serversList
                .distinctBy { it.groupId }
                .map {
                    GroupInfo
                        .newBuilder()
                        .setGroupId(it.groupId)
                        .setGroupType(it.groupType)
                        .setMaintenance(it.groupMaintenance)
                        .build()
                },
        )
        directory.reset(welcome.serversList)
        listed(welcome.serversList)
        welcome.serversList.forEach { groupChanged(it.groupId) }
        // The Welcome lacks groups without servers; their maintenance flag matters once one starts.
        queries.groups().whenComplete { groups, error ->
            if (error != null) {
                log.log(System.Logger.Level.WARNING, "Could not list the groups after the Welcome", error)
            } else {
                groups.forEach(network::know)
                (groups.map { it.groupId } + closedGroups).forEach(::groupChanged)
            }
        }
        queries.permissionGroups().whenComplete { groups, error ->
            if (error != null) {
                log.log(System.Logger.Level.WARNING, "Could not list the permission groups after the Welcome", error)
            } else {
                val ids = groups.map { it.permissionGroupId }
                permissionGroups.retainAll(ids.toSet())
                permissionGroups.addAll(ids)
            }
        }
        moderation.refreshTemplates()
        // Joins, switches and leaves reported while the session was gone never arrived.
        snapshot()
    }

    override fun lifecycle(event: ServerLifecycleChanged) {
        directory.apply(event)
        val state = event.state.name.removePrefix("SERVER_STATE_")
        notifyAdmins(
            messages.text(
                Message.NOTIFY_SERVER,
                "server" to event.displayName,
                "state" to state,
                "group" to event.groupId,
            ),
        )
    }

    override fun settingsChanged(before: NetworkSettingsUpdated) {
        super.settingsChanged(before)
        val now = network.settings
        if (now.maintenance == before.maintenance) return
        notifyAdmins(messages.text(Message.NOTIFY_NETWORK_MAINTENANCE, "status" to status(now.maintenance)))
        if (now.maintenance) {
            val message = texts.parse(now.maintenanceKickMessage)
            platform.onlinePlayers().filterNot { bypass(it.uuid) }.forEach { platform.kick(it.uuid, message) }
        }
    }

    override fun permissionGroupChanged(update: PermissionGroupUpdated) {
        if (update.deleted) {
            permissionGroups -= update.permissionGroupId
        } else {
            permissionGroups += update.permissionGroupId
        }
    }

    override fun groupChanged(groupId: String) {
        val maintenance = network.inMaintenance(groupId)
        val changed = if (maintenance) closedGroups.add(groupId) else closedGroups.remove(groupId)
        if (!changed) return
        notifyAdmins(
            messages.text(Message.NOTIFY_GROUP_MAINTENANCE, "group" to groupId, "status" to status(maintenance)),
        )
        if (!maintenance) return
        val players = platform.onlinePlayers().filterNot { bypass(it.uuid) }
        if (groupId == identity.groupId) {
            players.forEach { platform.kick(it.uuid, messages.text(Message.KICK_GROUP_MAINTENANCE)) }
            return
        }
        val inGroup = directory.ofGroup(groupId).map { it.id }.toSet()
        players.filter { it.serverId in inGroup }.forEach { moveOut(it.uuid, groupId) }
    }

    /** Sends a player out of a group that closed, to where the router lets them go instead. */
    private fun moveOut(
        player: UUID,
        groupId: String,
    ) = apply(
        player,
        sending(player, stranded = true) { full, players ->
            router.route(Destination.Group(groupId), bypass = false, full, players)
        },
    )

    override fun deliverOther(delivery: Delivery): CompletableFuture<DeliveryOutcome> =
        when (delivery.actionCase) {
            Delivery.ActionCase.TRANSFER -> transfer(delivery.transfer)
            Delivery.ActionCase.LINK_CODE -> linkCode(delivery.linkCode.playerUuid, delivery.linkCode.code)
            Delivery.ActionCase.ADMIN_OUTCOME -> adminOutcome(delivery.adminOutcome)
            else -> outcome(false, "not for a proxy")
        }

    private fun outcome(
        success: Boolean,
        message: String = "",
    ) = CompletableFuture.completedFuture(DeliveryOutcome(success, message))

    private fun transfer(request: TransferRequested): CompletableFuture<DeliveryOutcome> {
        val players =
            when (request.subjectCase) {
                TransferRequested.SubjectCase.REPLACED_LOGIN -> {
                    return replaced(UUID.fromString(request.replacedLogin.playerUuid))
                }

                TransferRequested.SubjectCase.PLAYER_UUID -> {
                    val player = UUID.fromString(request.playerUuid)
                    platform.onlinePlayers().filter { it.uuid == player }
                }

                TransferRequested.SubjectCase.FROM_SERVER_ID -> {
                    // Everyone on this proxy, when the controller moves them off it as it drains.
                    val all = request.fromServerId == identity.serverId
                    platform.onlinePlayers().filter { all || it.serverId == request.fromServerId }
                }

                TransferRequested.SubjectCase.SUBJECT_NOT_SET, null -> {
                    return outcome(false, "no player")
                }
            }
        // A player transfer reaches the player's proxy; one who left meanwhile is not here.
        if (players.isEmpty()) {
            return outcome(request.subjectCase == TransferRequested.SubjectCase.FROM_SERVER_ID, "nobody here")
        }
        return when (request.destinationCase) {
            TransferRequested.DestinationCase.KICK_MESSAGE -> {
                // Without a text of its own, the network is taking the server down.
                val message =
                    request.kickMessage.ifEmpty { null }?.let(texts::parse) ?: messages.text(Message.KICK_SHUTDOWN)
                players.forEach { platform.kick(it.uuid, message) }
                outcome(true)
            }

            TransferRequested.DestinationCase.PUNISHMENT -> {
                players.forEach { platform.kick(it.uuid, punishments.of(request.punishment, it.name)) }
                outcome(true)
            }

            TransferRequested.DestinationCase.SERVER_ID -> {
                val backend = directory[request.serverId] ?: return outcome(false, "unknown server")
                if (request.hasHiddenArrival()) {
                    bringBeside(players.first(), backend, request.hiddenArrival)
                } else {
                    move(players, Destination.Server(backend))
                }
            }

            TransferRequested.DestinationCase.GROUP_ID -> {
                val strategy = request.routingStrategy.takeIf { it != RoutingStrategy.ROUTING_STRATEGY_UNSPECIFIED }
                move(players, Destination.Group(request.groupId, strategy))
            }

            TransferRequested.DestinationCase.DESTINATION_NOT_SET, null -> {
                outcome(false, "no destination")
            }
        }
    }

    private fun linkCode(
        player: String,
        code: String,
    ): CompletableFuture<DeliveryOutcome> =
        tell(UUID.fromString(player), messages.text(Message.LINK_CODE, "code" to code))

    private fun adminOutcome(outcome: AdminOutcome): CompletableFuture<DeliveryOutcome> {
        val player = UUID.fromString(outcome.playerUuid)
        val note = cases.answer(outcome) ?: ChatNote(moderation.answer(outcome))
        return tell(player, note.text, note.actions)
    }

    /**
     * The team reads of reports, but never whom they are about, nor who switched that off (D-0363). Whoever caused it has
     * their own answer.
     */
    override fun caseChanged(change: CaseChanged) {
        if (change.newsCase == CaseChanged.NewsCase.NEWS_NOT_SET) return
        val assigned = if (change.hasAssigned()) change.assigned.playerUuid else null
        platform
            .onlinePlayers()
            .filter { player ->
                val uuid = player.uuid.toString()
                val meant = if (assigned != null) uuid == assigned else showsReports(player.uuid)
                meant && uuid != change.playerUuid && uuid != change.metadata.actor.playerUuid
            }.forEach { player ->
                cases.news(change, player.uuid)?.let { platform.message(player.uuid, it.text, it.actions) }
            }
    }

    private fun showsReports(player: UUID) =
        platform.hasPermission(player, PermissionNodes.MOD_REPORTS) &&
            permissions.rank(player)?.profile?.reportNoticesOff != true

    private fun tell(
        player: UUID,
        text: RichText,
        actions: List<ChatAction> = emptyList(),
    ): CompletableFuture<DeliveryOutcome> {
        val shown = platform.message(player, text, actions)
        return outcome(shown, if (shown) "" else "player not here")
    }

    // The player logged in again on another proxy, which holds their session now (D-0325).
    private fun replaced(player: UUID): CompletableFuture<DeliveryOutcome> {
        val here = platform.onlinePlayers().any { it.uuid == player }
        if (here) platform.kick(player, messages.text(Message.KICK_OTHER_LOGIN))
        return outcome(true)
    }

    // A player stays on their backend, or goes on to the one they are on their way to, when a move finds no room for them
    // (D-0176) or leads into a group in maintenance (D-0325). They are told, and the delivery reports both.
    private fun move(
        players: List<OnlinePlayer>,
        destination: Destination,
    ): CompletableFuture<DeliveryOutcome> {
        val (refused, admitted) = players.partition { isClosedTo(it.uuid, destination.groupId) }
        refused.forEach { platform.message(it.uuid, messages.text(Message.SWITCH_GROUP_MAINTENANCE)) }
        val (unplaced, placed) =
            admitted
                .map { it.uuid to route(it.uuid, destination) }
                .partition { (_, route) -> route == Route.NoRoom }
        unplaced.forEach { (player, _) -> platform.message(player, messages.text(Message.SWITCH_NO_ROOM)) }
        val moves = placed.map { (player, route) -> apply(player, route) }
        return CompletableFuture.allOf(*moves.toTypedArray()).thenApply {
            val counts =
                listOf(
                    unplaced.size to "had no room",
                    refused.size to "may not enter during maintenance",
                    moves.count { !it.join() } to "did not get there",
                )
            val problems =
                counts.filter { it.first > 0 }.map { (count, what) ->
                    "$count of ${players.size} players $what"
                }
            DeliveryOutcome(problems.isEmpty(), problems.joinToString())
        }
    }

    /** A moderator goes to somebody, hidden, however full that server is (D-0363). */
    private fun bringBeside(
        player: OnlinePlayer,
        backend: Backend,
        arrival: HiddenArrival,
    ): CompletableFuture<DeliveryOutcome> {
        visibility.hide(player.uuid, arrival.profileVersion)
        if (isClosedTo(player.uuid, backend.groupId)) {
            platform.message(player.uuid, messages.text(Message.SWITCH_GROUP_MAINTENANCE))
            return outcome(false, "may not enter during maintenance")
        }
        besides[player.uuid] = backend.id to UUID.fromString(arrival.besidePlayerUuid)
        return connect(player.uuid, backend).thenApply { arrived ->
            besides.remove(player.uuid)
            if (!arrived) platform.message(player.uuid, messages.text(Message.CASE_JOIN_FAILED))
            DeliveryOutcome(arrived, if (arrived) "" else "did not get there")
        }
    }

    /** Completes with false when the player did not reach the backend they were sent to. */
    private fun apply(
        player: UUID,
        route: Route,
    ): CompletableFuture<Boolean> {
        val reason =
            when (route) {
                is Route.To -> return connect(player, route.backend)
                is Route.Kick -> route.reason
                Route.NoRoom -> Message.KICK_NO_SERVERS
            }
        platform.kick(player, messages.text(reason))
        return CompletableFuture.completedFuture(true)
    }

    private fun connect(
        player: UUID,
        backend: Backend,
    ): CompletableFuture<Boolean> =
        platform.connect(player, backend).whenComplete { arrived, _ ->
            if (arrived == true) return@whenComplete
            // They are not on their way there any more, say because they were changing servers already.
            enRoute.computeIfPresent(player) { _, route -> route.takeIf { it.backendId != backend.id } }
        }

    private fun snapshot() {
        val players =
            platform.onlinePlayers().map {
                SnapshotPlayer
                    .newBuilder()
                    .setPlayerUuid(it.uuid.toString())
                    .setPlayerName(it.name)
                    .setServerId(it.serverId.orEmpty())
                    .build()
            }
        session.send(
            SessionRequest.newBuilder().setPlayerSnapshot(PlayerSnapshot.newBuilder().addAllPlayers(players)).build(),
        )
    }

    private fun report(
        player: UUID,
        activity: PlayerActivityReport.Builder.() -> Unit,
    ) {
        val report = PlayerActivityReport.newBuilder().setPlayerUuid(player.toString()).apply(activity)
        session.send(SessionRequest.newBuilder().setPlayerActivity(report).build())
    }

    private fun notifyAdmins(text: RichText) =
        platform
            .onlinePlayers()
            .filter {
                platform.hasPermission(it.uuid, PermissionNodes.NOTIFY)
            }.forEach { platform.message(it.uuid, text) }

    private fun isClosedTo(
        player: UUID,
        groupId: String,
    ) = network.inMaintenance(groupId) && !bypass(player)

    private fun bypass(player: UUID) = platform.hasPermission(player, PermissionNodes.MAINTENANCE_BYPASS)

    /** The player counts (D-0142), and the servers themselves: a lifecycle event that got lost is never repeated. */
    private fun refreshServers() {
        val asked = directory.changes()
        queries.servers().whenComplete { servers, error ->
            if (error != null) {
                // Routing goes on with the last counts, so a full backend may take players until a refresh works.
                if (!refreshFailing.getAndSet(true)) {
                    log.log(System.Logger.Level.WARNING, "Could not refresh the servers; retrying quietly", error)
                }
            } else {
                if (refreshFailing.getAndSet(false)) log.log(System.Logger.Level.INFO, "The servers refresh again")
                directory.reconcile(servers, asked)
                listed(servers)
            }
        }
    }

    /** The network's servers as the gateway lists them now: who plays where, and this proxy's own name. */
    private fun listed(servers: List<ServerInfo>) {
        servers.firstOrNull { it.serverId == identity.serverId }?.let { displayName = it.displayName }
        val mine = visiblePlayers().groupingBy { it.serverId }.eachCount()
        otherProxies = servers.associate { it.serverId to (it.players - (mine[it.serverId] ?: 0)).coerceAtLeast(0) }
        playersElsewhere =
            servers
                .filter { it.groupType == GroupType.GROUP_TYPE_PROXY && it.serverId != identity.serverId }
                .sumOf { it.players }
    }

    /**
     * Decides where player goes and remembers it, one at a time, since each login must count the routes decided before
     * it. A [stranded] player cannot stay where they are: heartbeats still count players who just left, so when every
     * backend looks full, one with room for this proxy's own players is tried, whose own limit decides (D-0311).
     */
    private fun sending(
        player: UUID,
        stranded: Boolean = false,
        decide: (full: Set<String>, players: (Backend) -> Int) -> Route,
    ): Route =
        routing.withLock {
            val oldest = clock.instant().minus(EN_ROUTE)
            fullSince.values.removeIf { it < oldest }
            val full = fullSince.keys.toSet()
            val own = ownPlayers(oldest)
            val counted = decide(full) { backend -> (otherProxies[backend.id] ?: 0) + own(backend) }
            val decided = if (stranded && counted == Route.NoRoom) decide(full, own) else counted
            decided.also { route ->
                if (route is Route.To) {
                    enRoute[player] = EnRoute(route.backend.id, clock.instant())
                } else {
                    enRoute.remove(player)
                }
            }
        }

    // This proxy's players on a backend, counted live, and those on their way there (D-0176). A route counts until its
    // player arrives or is older than [oldest], say because the backend refused them; a backend that turned a player
    // away as full is left out for as long (fullSince).
    private fun ownPlayers(oldest: Instant): (Backend) -> Int {
        val online = platform.onlinePlayers()
        val where = online.associate { it.uuid to it.serverId }
        enRoute.entries.removeIf { (player, route) -> route.since < oldest || where[player] == route.backendId }
        val here = online.filterNot { visibility.isHidden(it.uuid) }.groupingBy { it.serverId }.eachCount()
        val coming =
            enRoute
                .filterKeys { !visibility.isHidden(it) }
                .values
                .groupingBy { it.backendId }
                .eachCount()
        return { backend -> (here[backend.id] ?: 0) + (coming[backend.id] ?: 0) }
    }

    private fun status(enabled: Boolean) =
        messages.text(if (enabled) Message.STATUS_ENABLED else Message.STATUS_DISABLED)

    private companion object {
        val SNAPSHOT: Duration = Duration.ofSeconds(60)
        val SERVERS: Duration = Duration.ofSeconds(5)
        val CHAT: Duration = Duration.ofSeconds(1)
        val TEMPLATES: Duration = Duration.ofMinutes(1)

        // Longer than a backend takes to accept a player.
        val EN_ROUTE: Duration = Duration.ofSeconds(15)
    }
}
