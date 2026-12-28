package io.ogwars.cloud.controller.consume

import io.ogwars.cloud.contracts.events.v1.EventMetadata
import io.ogwars.cloud.contracts.events.v1.ProxyPlayersSnapshot
import io.ogwars.cloud.contracts.events.v1.SnapshotPlayer
import io.ogwars.cloud.contracts.toTimestamp
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.controller.login.LoginResolver
import io.ogwars.cloud.controller.punishment.InMemoryPunishmentStore
import io.ogwars.cloud.controller.readmodel.InMemoryPermissionGroupStore
import io.ogwars.cloud.controller.readmodel.InMemoryPlayerStore
import io.ogwars.cloud.controller.readmodel.permissionGroup
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.session.PlayerSession
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.ogwars.cloud.livestate.ValkeySessionStore
import io.ogwars.cloud.messaging.NonRetryableEventException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class PlayerSnapshotHandlerTest {
    private val f = LifecycleFixture(listOf(group(id = "lobby")))
    private val sessions = ValkeySessionStore(TestValkey.connection)
    private val players = InMemoryPlayerStore()
    private val logins =
        LoginResolver(
            players,
            InMemoryPermissionGroupStore(permissionGroup("default", isDefault = true)),
            InMemoryPunishmentStore(players),
            f.network,
            sessions,
            ValkeyReadModelStore(TestValkey.connection),
            f.clock,
        )
    private val handler = PlayerSnapshotHandler(sessions, logins)
    private val proxy = UUID.randomUUID()
    private val otherProxy = UUID.randomUUID()
    private val takenAt = f.clock.instant()
    private val longAgo = takenAt.minus(Duration.ofMinutes(5))

    private fun session(
        holder: UUID,
        connectedAt: Instant,
    ) = UUID.randomUUID().also { sessions.put(PlayerSession(it, "p", holder, null, "default", 0, connectedAt)) }

    private fun onServer(
        holder: UUID,
        server: UUID,
        since: Instant,
    ) = UUID.randomUUID().also {
        sessions.put(PlayerSession(it, "Steve", holder, server, "default", 0, longAgo, serverSince = since))
    }

    private fun entry(
        player: UUID,
        server: UUID? = null,
    ): SnapshotPlayer =
        SnapshotPlayer
            .newBuilder()
            .setPlayerUuid(player.toString())
            .setPlayerName("Steve")
            .setServerId(server?.toString().orEmpty())
            .build()

    private fun snapshot(vararg players: SnapshotPlayer) =
        ProxyPlayersSnapshot
            .newBuilder()
            .setMetadata(EventMetadata.newBuilder().setOccurredAt(takenAt.toTimestamp()))
            .setProxyId(proxy.toString())
            .addAllPlayers(players.toList())
            .build()

    @Test
    fun `a listed player without a session gets it back`() {
        val lost = UUID.randomUUID()
        val server = UUID.randomUUID()

        handler.handle(snapshot(entry(lost, server)))

        val restored = sessions.get(lost)?.value
        restored?.proxyId shouldBe proxy
        restored?.serverId shouldBe server
        restored?.permissionGroupId shouldBe "default"
    }

    @Test
    fun `a snapshot with a name no player has is refused for good`() {
        val forged = entry(UUID.randomUUID()).toBuilder().setPlayerName("a\u0000b").build()

        shouldThrow<NonRetryableEventException> { handler.handle(snapshot(forged)) }
    }

    @Test
    fun `a snapshot from before a player left does not bring them back, a later one does`() {
        val gone = UUID.randomUUID()
        val back = UUID.randomUUID()
        sessions.markLeft(gone, takenAt.plusMillis(1))
        sessions.markLeft(back, takenAt.minusMillis(1))

        handler.handle(snapshot(entry(gone), entry(back)))

        sessions.get(gone) shouldBe null
        sessions.get(back) shouldNotBe null
    }

    @Test
    fun `a player whose switch got lost is put on the server the proxy lists`() {
        val server = UUID.randomUUID()
        val moved = onServer(proxy, UUID.randomUUID(), since = longAgo)
        val firstServer = session(proxy, longAgo)

        handler.handle(snapshot(entry(moved, server), entry(firstServer, server)))

        sessions.get(moved)?.value?.serverId shouldBe server
        sessions.get(moved)?.value?.serverSince shouldBe takenAt
        sessions.get(firstServer)?.value?.serverId shouldBe server
    }

    @Test
    fun `a snapshot does not undo a fresh switch, an unknown server or another proxy's session`() {
        val current = UUID.randomUUID()
        val stale = UUID.randomUUID()
        // Velocity reports a switch a moment before its own player list shows the new server.
        val switching = onServer(proxy, current, since = takenAt.minusMillis(5))
        val switchedSince = onServer(proxy, current, since = takenAt.plusSeconds(1))
        val between = onServer(proxy, current, since = longAgo)
        val elsewhere = onServer(otherProxy, current, since = longAgo)

        handler.handle(
            snapshot(entry(switching, stale), entry(switchedSince, stale), entry(between), entry(elsewhere, stale)),
        )

        listOf(switching, switchedSince, between, elsewhere)
            .map { sessions.get(it)?.value?.serverId } shouldBe List(4) { current }
    }

    @Test
    fun `a restore leaves alone the session a login created since the snapshot read none`() {
        val player = UUID.randomUUID()
        sessions.put(PlayerSession(player, "Steve", otherProxy, null, "default", 0, takenAt))

        logins.restore(player, "Steve", proxy, null, takenAt) shouldBe false

        sessions.get(player)?.value?.proxyId shouldBe otherProxy
    }

    @Test
    fun `stale sessions beyond the first page are dropped too`() {
        val stale = List(STALE_PAGES) { session(proxy, longAgo) }

        handler.handle(snapshot())

        stale.count { sessions.get(it) != null } shouldBe 0
    }

    @Test
    fun `a session whose login is still being completed is kept, though the snapshot does not list it yet`() {
        // The controller writes the session while the proxy still holds the login, before the proxy counts the player.
        val loggingIn = session(proxy, takenAt.minusSeconds(10))

        handler.handle(snapshot())

        sessions.get(loggingIn) shouldNotBe null
    }

    @Test
    fun `only this proxy's older sessions it no longer lists are dropped`() {
        val stale = session(proxy, longAgo)
        val joinedSince = session(proxy, takenAt.plusSeconds(1))
        val elsewhere = session(otherProxy, longAgo)
        val listed = session(proxy, longAgo)

        handler.handle(snapshot(entry(listed)))

        sessions.get(stale) shouldBe null
        sessions.get(joinedSince) shouldNotBe null
        sessions.get(elsewhere) shouldNotBe null
        sessions.get(listed) shouldNotBe null
    }

    private companion object {
        // More than two of the handler's pages of 500.
        const val STALE_PAGES = 1_001
    }
}
