package io.ogwars.cloud.node.core.runtime

import io.ogwars.cloud.contracts.node.v1.Delivery
import io.ogwars.cloud.contracts.node.v1.NpcChangeRequest
import io.ogwars.cloud.contracts.node.v1.PortalChangeRequest
import io.ogwars.cloud.contracts.node.v1.SessionRequest
import io.ogwars.cloud.contracts.node.v1.Welcome
import io.ogwars.cloud.node.client.DeliveryOutcome
import io.ogwars.cloud.node.client.NodeSession
import io.ogwars.cloud.node.client.SessionListener
import io.ogwars.cloud.node.core.forwarding.ForwardedLogin
import io.ogwars.cloud.node.core.moderation.ChatRules
import io.ogwars.cloud.node.core.moderation.WritingGuard
import io.ogwars.cloud.node.core.permission.Rank
import io.ogwars.cloud.node.core.query.NodeQueries
import io.ogwars.cloud.node.core.sdk.ServerApi
import io.ogwars.cloud.node.core.sdk.toProto
import io.ogwars.cloud.node.core.text.Message
import io.ogwars.cloud.node.core.text.Messages
import io.ogwars.cloud.node.core.text.StoredTexts
import io.ogwars.cloud.sdk.OgCloudServer
import io.ogwars.cloud.sdk.RuntimeNpcs
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService

/**
 * A game server's runtime on any platform: ranks of the players here, game state, NPC updates, and worlds that stay still
 * while they are read. [data] is the server's directory, where it runs; [files] looks into it, on a thread of its own, so
 * that a volume that hangs does not silence the heartbeats.
 */
class ServerRuntime(
    identity: NodeIdentity,
    private val platform: ServerPlatform,
    queries: NodeQueries,
    messages: Messages,
    texts: StoredTexts,
    scheduler: ScheduledExecutorService,
    callbacks: Executor,
    npcs: RuntimeNpcs,
    data: Path = Path.of(""),
    private val files: ScheduledExecutorService = daemonScheduler("ogcloud-files"),
    nanoTime: () -> Long = System::nanoTime,
    clock: Clock = Clock.systemUTC(),
    sessionOf: (SessionListener) -> NodeSession,
) : NodeRuntime(identity, platform, queries, messages, texts, scheduler, callbacks, clock, sessionOf) {
    private val server =
        ServerApi(identity, queries, session, messages, live, ready, callbacks, mutes, npcs) { player ->
            platform.onlinePlayers().any { it.uuid == player }
        }
    override val api: OgCloudServer = server
    override val gameState get() = server.gameState.toProto()

    private val chatRules =
        ChatRules(queries, messages, nanoTime) { held ->
            session.send(SessionRequest.newBuilder().setHeldMessage(held).build())
        }

    /** Asked before anybody else gets to read what a player writes here. */
    val writing = WritingGuard(mutes, chatRules, permissions, network)

    // Hidden moderators on their way in, and whom they come to stand beside (D-0363). Every login says it anew.
    private val besides = ConcurrentHashMap<UUID, UUID>()
    private val worldHold = WorldHold(data, platform, nanoTime)

    override fun startTasks() {
        every(HOLD_CHECK, "world hold", files, worldHold::check)
        every(RULES_UPKEEP, "chat rules upkeep") {
            chatRules.upkeep(platform.onlinePlayers().mapTo(HashSet(), OnlinePlayer::uuid))
        }
    }

    /** On the server thread, before the server saves its worlds a last time; [close] may come after that. */
    fun stopping() = worldHold.close()

    override fun close() {
        stopping()
        super.close()
        files.shutdown()
    }

    /** On the server thread, before the server saves [world] and forgets it. */
    fun unloading(world: ServerWorld) = worldHold.unloading(world)

    /** A proxy vouched for the player's login, before anybody here hears of them (D-0363). */
    fun arriving(login: ForwardedLogin) {
        visibility.forget(login.uuid)
        besides.remove(login.uuid)
        val hidden = login.hidden ?: return
        visibility.hide(login.uuid, hidden.since)
        hidden.beside?.let { besides[login.uuid] = it }
    }

    /** Whether the player may come although the server calls itself full: hidden moderators take no place. */
    fun admitsPastLimit(player: UUID): Boolean {
        if (visibility.isHidden(player)) return true
        val (hidden, others) =
            platform.onlinePlayers().filter { it.uuid != player }.partition { visibility.isHidden(it.uuid) }
        return hidden.isNotEmpty() && others.size < identity.maxPlayers
    }

    fun joined(player: UUID): CompletableFuture<Rank?> {
        besides.remove(player)?.let { bringBeside(player, it) }
        return loadRank(player)
    }

    fun left(player: UUID) {
        // Whatever the server still says of them, it says after this.
        visibility.hiddenSince(player)?.let { visibility.hide(player, it) }
        permissions.unload(player)
        chatRules.forget(player)
    }

    private fun bringBeside(
        player: UUID,
        target: UUID,
    ): CompletableFuture<Boolean> =
        platform.bringBeside(player, target).whenComplete { there, error ->
            if (error != null) log.log(System.Logger.Level.WARNING, "Bringing $player beside $target failed", error)
            if (there != true) platform.message(player, messages.text(Message.CASE_JOIN_FAILED))
        }

    /** A moderator who is here already is to hide and stand beside somebody; their proxy brings everybody else. */
    override fun deliverOther(delivery: Delivery): CompletableFuture<DeliveryOutcome> {
        val transfer = delivery.transfer
        if (!transfer.hasHiddenArrival()) return super.deliverOther(delivery)
        val player = UUID.fromString(transfer.playerUuid)
        visibility.hide(player, transfer.hiddenArrival.profileVersion)
        ranksChanged(setOf(player))
        return bringBeside(player, UUID.fromString(transfer.hiddenArrival.besidePlayerUuid))
            .thenApply { there -> DeliveryOutcome(there, if (there) "" else "did not get there") }
    }

    /** Sends an in-game admin's NPC change for the API (D-0129); false while the session is down. */
    fun requestNpcChange(change: NpcChangeRequest.Builder): Boolean =
        session.send(SessionRequest.newBuilder().setNpcChange(change).build())

    /** The same for a portal (D-0361). */
    fun requestPortalChange(change: PortalChangeRequest.Builder): Boolean =
        session.send(SessionRequest.newBuilder().setPortalChange(change).build())

    // The gateway does not replay what changed before a session opened.
    override fun welcomed(welcome: Welcome) {
        npcsChanged()
        portalsChanged()
        chatRulesChanged()
    }

    override fun npcsChanged() = platform.npcsChanged()

    override fun portalsChanged() = platform.portalsChanged()

    override fun chatRulesChanged() = chatRules.refresh()

    private companion object {
        val HOLD_CHECK: Duration = Duration.ofSeconds(1)
        val RULES_UPKEEP: Duration = Duration.ofSeconds(30)
    }
}
