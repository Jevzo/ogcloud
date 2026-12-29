package io.ogwars.cloud.node.core.permission

import io.ogwars.cloud.contracts.events.v1.PermissionGroupUpdated
import io.ogwars.cloud.contracts.events.v1.PlayerPermissionsUpdated
import io.ogwars.cloud.contracts.events.v1.Punishment
import io.ogwars.cloud.contracts.events.v1.PunishmentKind
import io.ogwars.cloud.contracts.node.v1.PermissionGroup
import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.node.core.MutableClock
import io.ogwars.cloud.node.core.query.FakeQueries
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture

class PermissionCacheTest {
    private val queries = FakeQueries()
    private val clock = MutableClock(Instant.parse("2026-12-28T17:00:00Z"))
    private val cache = PermissionCache(queries, clock)
    private val steve = UUID.randomUUID()

    private fun group(
        id: String,
        version: Long,
        vararg nodes: String,
    ) = PermissionGroup
        .newBuilder()
        .setPermissionGroupId(id)
        .setVersion(version)
        .addAllPermissions(nodes.toList())
        .build()

    private fun profile(
        group: String,
        version: Long,
    ) = PlayerProfile
        .newBuilder()
        .setPlayerUuid(steve.toString())
        .setPermissionGroupId(group)
        .setVersion(version)
        .build()

    init {
        queries.permissionGroups["default"] = group("default", 1, "lobby.join")
        queries.permissionGroups["admin"] = group("admin", 1, "*")
    }

    @Test
    fun `a loaded rank decides permissions, the platform decides with the permission system off`() {
        cache.load(steve, profile("default", 1)).join()

        cache.decide(steve, "lobby.join", permissionSystemEnabled = true) shouldBe Decision.ALLOW
        cache.decide(steve, "ogcloud.admin.server", permissionSystemEnabled = true) shouldBe Decision.DENY
        cache.decide(steve, "lobby.join", permissionSystemEnabled = false) shouldBe Decision.DEFAULT
        cache.decide(UUID.randomUUID(), "lobby.join", permissionSystemEnabled = true) shouldBe Decision.DENY
    }

    @Test
    fun `the wildcard grants everything`() {
        cache.load(steve, profile("admin", 1)).join()

        cache.decide(steve, "anything.at.all", permissionSystemEnabled = true) shouldBe Decision.ALLOW
    }

    @Test
    fun `a backend asks the gateway for the profile, a rank change reloads it, an older one does not`() {
        queries.profiles[steve] = profile("default", 2)
        cache.load(steve).join()

        queries.profiles[steve] = profile("admin", 3)
        cache.refresh(update(version = 1)).join() shouldBe null
        cache.rank(steve)?.group?.permissionGroupId shouldBe "default"
        cache
            .refresh(update(version = 3))
            .join()
            ?.group
            ?.permissionGroupId shouldBe "admin"
    }

    @Test
    fun `a changed permission group reaches every holder`() {
        cache.load(steve, profile("default", 1)).join()
        queries.permissionGroups["default"] = group("default", 2, "lobby.join", "lobby.fly")

        val changed = cache.refresh(PermissionGroupUpdated.newBuilder().setPermissionGroupId("default").build()).join()

        changed shouldContainExactly setOf(steve)
        cache.decide(steve, "lobby.fly", permissionSystemEnabled = true) shouldBe Decision.ALLOW
    }

    // While the gateway is away, players join without a rank and must not stay so until they leave.
    @Test
    fun `a rank that failed to load is there after the next retry`() {
        queries.pendingProfiles[steve] = CompletableFuture.failedFuture(IllegalStateException("the gateway is away"))
        cache.load(steve).handle { _, _ -> }.join()
        cache.rank(steve) shouldBe null
        queries.profiles[steve] = profile("default", 1)

        cache.reloadPending().join() shouldContainExactly setOf(steve)

        cache.rank(steve)?.group?.permissionGroupId shouldBe "default"
        cache.reloadPending().join() shouldBe emptySet()
    }

    // The gateway tells a server everything only once the player's session names it, a moment after they came.
    @Test
    fun `what a profile lacked at first is there after the next retry, and is not lost again`() {
        val partial = profile("default", 1).toBuilder().setElsewhere(true).build()
        queries.profiles[steve] = partial
        cache.load(steve).join()
        cache.decide(steve, "lobby.join", permissionSystemEnabled = true) shouldBe Decision.ALLOW
        clock.advance(Duration.ofSeconds(10))

        queries.profiles[steve] = profile("default", 1)
        // Nothing new for whoever draws names and ranks.
        cache.reloadPending().join() shouldBe emptySet()
        cache.rank(steve)?.profile shouldBe profile("default", 1)

        queries.profiles[steve] = partial
        cache.reloadAll().join() shouldBe emptySet()
        cache.rank(steve)?.profile shouldBe profile("default", 1)

        val hidden = profile("default", 1).toBuilder().setHidden(true).build()
        cache.unload(steve)
        cache.load(steve).join()
        queries.profiles[steve] = hidden
        cache.reloadPending().join() shouldContainExactly setOf(steve)
        cache.rank(steve)?.profile shouldBe hidden
    }

    // The session of somebody who is here can be missing for a moment, as after a failover, while the team acts.
    @Test
    fun `what is new counts although the rest comes later, and nobody who hides shows meanwhile`() {
        val mute = Punishment.newBuilder().setKind(PunishmentKind.PUNISHMENT_KIND_MUTE).build()
        queries.profiles[steve] = profile("default", 1).toBuilder().setHidden(true).build()
        cache.load(steve).join()
        clock.advance(Duration.ofSeconds(10))
        val muted = profile("admin", 2).toBuilder().setMute(mute).setElsewhere(true)
        queries.profiles[steve] = muted.build()

        repeat(2) { cache.reloadAll().join() }

        cache.rank(steve)?.profile shouldBe muted.setHidden(true).build()
        cache.decide(steve, "anything", permissionSystemEnabled = true) shouldBe Decision.ALLOW
        val whole = profile("admin", 2).toBuilder().setMute(mute.toBuilder().setReason("Spam")).build()
        queries.profiles[steve] = whole
        cache.reloadPending().join() shouldContainExactly setOf(steve)
        cache.rank(steve)?.profile shouldBe whole
    }

    @Test
    fun `only those who have just come are asked for again at once`() {
        queries.profiles[steve] = profile("default", 1).toBuilder().setElsewhere(true).build()
        cache.load(steve).join()
        queries.profiles[steve] = profile("admin", 2)

        cache.reloadArrivals().join() shouldContainExactly setOf(steve)
        queries.profiles[steve] = profile("default", 3)
        cache.reloadArrivals().join() shouldBe emptySet()
    }

    // The change went to the server they left, since their session still named it.
    @Test
    fun `a change that comes while a player switches here is there after the next retry`() {
        queries.profiles[steve] = profile("default", 1)
        cache.load(steve).join()
        queries.profiles[steve] = profile("admin", 2)

        cache.reloadPending().join() shouldContainExactly setOf(steve)

        clock.advance(Duration.ofSeconds(10))
        queries.profiles[steve] = profile("default", 3)
        cache.reloadPending().join() shouldBe emptySet()
    }

    @Test
    fun `a rank that loads after its player left is dropped`() {
        val answer = CompletableFuture<PlayerProfile?>()
        queries.pendingProfiles[steve] = answer
        val loading = cache.load(steve)
        cache.unload(steve)
        answer.complete(profile("default", 1))
        loading.join()

        cache.rank(steve) shouldBe null
        queries.profiles[steve] = profile("default", 1)
        cache.load(steve).join()
        cache.rank(steve)?.group?.permissionGroupId shouldBe "default"
    }

    @Test
    fun `a rank change that comes while the rank still loads is not lost to the older answer`() {
        val older = CompletableFuture<PlayerProfile?>()
        queries.pendingProfiles[steve] = older
        val loading = cache.load(steve)
        queries.profiles[steve] = profile("admin", 2)
        cache.refresh(update(version = 2)).join()
        older.complete(profile("default", 1))
        loading.join()

        cache.rank(steve)?.group?.permissionGroupId shouldBe "admin"
    }

    @Test
    fun `loading every rank again asks for each group once and names only those it changed`() {
        val alex = UUID.randomUUID()
        val others = List(3) { UUID.randomUUID() }
        (others + steve + alex).forEach {
            queries.profiles[it] = profile("default", 1)
            cache.load(it).join()
        }
        queries.profiles[alex] = profile("admin", 2)
        queries.askedGroups.clear()

        cache.reloadAll().join() shouldBe setOf(alex)

        queries.askedGroups shouldContainExactlyInAnyOrder listOf("default", "admin")
    }

    // A reload asks for a group once, for everybody, and may still wait for a player's profile when the group changes.
    @Test
    fun `a group that changes while every rank is loaded again keeps the change`() {
        val alex = UUID.randomUUID()
        listOf(steve, alex).forEach {
            queries.profiles[it] = profile("default", 1)
            cache.load(it).join()
        }
        val late = CompletableFuture<PlayerProfile?>()
        queries.pendingProfiles[steve] = late
        val reloading = cache.reloadAll()

        queries.permissionGroups["default"] = group("default", 2)
        cache.refresh(PermissionGroupUpdated.newBuilder().setPermissionGroupId("default").build()).join()
        late.complete(profile("default", 1))
        reloading.join()

        cache.decide(steve, "lobby.join", permissionSystemEnabled = true) shouldBe Decision.DENY
    }

    @Test
    fun `a rank change racing the player's quit does not bring the rank back`() {
        cache.load(steve, profile("default", 1)).join()
        val answer = CompletableFuture<PlayerProfile?>()
        queries.pendingProfiles[steve] = answer
        val refreshing = cache.refresh(update(version = 2))
        cache.unload(steve)
        answer.complete(profile("admin", 2))

        refreshing.join() shouldBe null
        cache.rank(steve) shouldBe null
        cache.reloadAll().join() shouldBe emptySet()
    }

    private fun update(version: Long) =
        PlayerPermissionsUpdated
            .newBuilder()
            .setPlayerUuid(steve.toString())
            .setVersion(version)
            .build()
}
