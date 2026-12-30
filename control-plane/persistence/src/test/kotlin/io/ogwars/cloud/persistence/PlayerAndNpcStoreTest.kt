package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.ScalingPolicy
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.npc.Location
import io.ogwars.cloud.domain.npc.Npc
import io.ogwars.cloud.domain.npc.NpcAction
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.privacy.FormerName
import io.ogwars.cloud.domain.store.GroupStore
import io.ogwars.cloud.domain.store.NpcStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.UUID

@PersistenceTest
class PlayerAndNpcStoreTest(
    @Autowired private val players: PlayerStore,
    @Autowired private val npcs: NpcStore,
    @Autowired private val groups: GroupStore,
    @Autowired private val jdbc: JdbcClient,
) {
    private val uuid = UUID.fromString("00000000-0000-0000-0000-00000000abcd")

    @Test
    fun `first sight creates the player, later sights refresh name and time but keep the rank`() {
        val created = players.recordSeen(uuid, "Jevzo", NOW, PlayerRank(uuid, "default", null))
        created.firstSeenAt shouldBe NOW

        val later = players.recordSeen(uuid, "JevzoRenamed", NOW.plusSeconds(60), PlayerRank(uuid, "default", null))

        later.name shouldBe "JevzoRenamed"
        later.firstSeenAt shouldBe NOW
        later.lastSeenAt shouldBe NOW.plusSeconds(60)
        players.findByName("jevzorenamed")?.uuid shouldBe uuid
    }

    @Test
    fun `what a player was called before is kept with until when, and goes with them`() {
        val names = listOf("Jevzo", "Notch", "NOTCH", "Jevzo", "Notch")
        names.forEachIndexed { index, name ->
            players.recordSeen(uuid, name, NOW.plusSeconds(index.toLong()), PlayerRank(uuid, "default", null))
        }

        players.formerNames(uuid) shouldContainExactly
            listOf("Jevzo" to 4L, "NOTCH" to 3L, "Jevzo" to 1L).map { (name, at) ->
                FormerName(name, NOW.plusSeconds(at))
            }
        players.delete(uuid)
        players.formerNames(uuid) shouldBe emptyList()
    }

    // Autocommit, as at a login; a trigger sees the setting each write commits with (D-0181).
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `only a login's record commits without waiting for the disk`() {
        jdbc.sql("create table commit_modes (mode text)").update()
        jdbc
            .sql(
                """
                create function record_commit_mode() returns trigger language plpgsql as ${'$'}${'$'}
                begin
                    insert into commit_modes values (current_setting('synchronous_commit'));
                    return new;
                end ${'$'}${'$'}
                """.trimIndent(),
            ).update()
        jdbc
            .sql(
                "create trigger record_commit_mode before insert or update on players for each row execute function record_commit_mode()",
            ).update()
        try {
            players.recordSeen(uuid, "Jevzo", NOW, PlayerRank(uuid, "default", null))
            players.updateRank(PlayerRank(uuid, "default", null))

            jdbc.sql("select mode from commit_modes").query(String::class.java).list() shouldContainExactly
                listOf("off", "on")
        } finally {
            jdbc.sql("drop trigger record_commit_mode on players").update()
            jdbc.sql("drop function record_commit_mode()").update()
            jdbc.sql("drop table commit_modes").update()
            players.delete(uuid)
        }
    }

    @Test
    fun `a moderator hides and shows again, and only a change raises the version`() {
        players.recordSeen(uuid, "Jevzo", NOW, PlayerRank(uuid, "default", null))

        val hidden = players.setHidden(uuid, true, NOW)

        players.setHidden(uuid, true, NOW.plusSeconds(9)) shouldBe hidden
        players.find(uuid)?.let { it.hiddenSince to it.rankVersion } shouldBe (NOW to hidden)
        players.setHidden(uuid, false, NOW) shouldBe hidden + 1
        players.setHidden(uuid, false, NOW) shouldBe hidden + 1
        players.find(uuid)?.hidden shouldBe false
        shouldThrow<NoSuchElementException> { players.setHidden(UUID(0, 9), true, NOW) }
    }

    @Test
    fun `names are looked up for many players at once`() {
        players.recordSeen(uuid, "Jevzo", NOW, PlayerRank(uuid, "default", null))

        players.names(listOf(uuid, UUID(0, 9))) shouldBe mapOf(uuid to "Jevzo")
        players.names(emptyList()) shouldBe emptyMap()
    }

    @Test
    fun `known players are listed by uuid and narrowed by name, wildcards taken literally`() {
        val first = UUID(0, 1)
        val second = UUID(0, 2)
        players.recordSeen(second, "Jevzo_2", NOW, PlayerRank(second, "default", null))
        players.recordSeen(first, "jevzo", NOW, PlayerRank(first, "default", null))
        players.recordSeen(uuid, "Notch", NOW, PlayerRank(uuid, "default", null))

        players.list(namePrefix = "JEV", after = null, limit = 10).map { it.uuid } shouldContainExactly
            listOf(first, second)
        players.list(namePrefix = "jevzo_", after = null, limit = 10).map { it.uuid } shouldContainExactly
            listOf(second)
        players.list(namePrefix = "%", after = null, limit = 10) shouldBe emptyList()
        players.list(namePrefix = null, after = first, limit = 1).map { it.uuid } shouldContainExactly listOf(second)
        players.list(namePrefix = null, after = null, limit = 10, rank = "nobody-has-it") shouldBe emptyList()
    }

    @Test
    fun `a search shows the exact name first, then who came last`() {
        listOf("Maximus", "Maxine", "max", "Notch", "Ma%").forEachIndexed { at, name ->
            val id = UUID(0, 9L - at)
            players.recordSeen(id, name, NOW.plusSeconds(at.toLong()), PlayerRank(id, "default", null))
        }

        players.search("MAX", limit = 2).map { it.name } shouldContainExactly listOf("max", "Maxine")
        players.search("maxi", limit = 10).map { it.name } shouldContainExactly listOf("Maxine", "Maximus")
        players.search("ma%", limit = 10).map { it.name } shouldContainExactly listOf("Ma%")
    }

    @Test
    fun `rank changes bump the version and expired ranks are found`() {
        players.recordSeen(uuid, "Jevzo", NOW, PlayerRank(uuid, "default", null))

        val version = players.updateRank(PlayerRank(uuid, "default", NOW.minusSeconds(1)))

        version shouldBe 1
        players.withExpiredRanks(NOW, limit = 10).map { it.uuid } shouldContainExactly listOf(uuid)
        players.resetExpiredRank(uuid, "default", NOW) shouldBe 2
        players.find(uuid)?.rank?.expiresAt shouldBe null
    }

    @Test
    fun `a rank an admin changed since it expired is not reset`() {
        val uuid = UUID.randomUUID()
        players.recordSeen(uuid, "Steve", NOW, PlayerRank(uuid, "default", null))
        players.updateRank(PlayerRank(uuid, "default", NOW.minusSeconds(1)))
        players.updateRank(PlayerRank(uuid, "default", null))

        players.resetExpiredRank(uuid, "default", NOW) shouldBe null
        players.find(uuid)?.rankVersion shouldBe 2
    }

    @Test
    fun `npcs keep their click actions`() {
        groups.create(
            Group(
                GroupId("hub"),
                GroupType.DYNAMIC,
                "paper-26.3",
                ScalingPolicy(1, 2, 50, 0.8, 0.3, Duration.ZERO),
                Duration.ZERO,
                false,
            ),
        )
        val npc =
            Npc(
                id = UUID.randomUUID(),
                groupId = GroupId("hub"),
                location = Location("world", 1.5, 64.0, -3.5, 90f, 0f),
                title = "<green>Bedwars",
                leftClick = NpcAction.Transfer(GroupId("bedwars"), RoutingStrategy.MOST_FILLED),
                rightClick = NpcAction.Transfer(GroupId("bedwars"), null),
            )

        npcs.create(npc)
        npcs.update(expectedVersion = 0, npc.copy(title = "<green>Bedwars 4x4"))
        // An in-game create that Kafka delivers again undoes nothing.
        npcs.create(npc)

        npcs.findByGroup(GroupId("hub")) shouldContainExactly
            listOf(Revisioned(npc.copy(title = "<green>Bedwars 4x4"), 1))
        npcs.findAll() shouldBe npcs.findByGroup(GroupId("hub"))
        shouldThrow<StaleUpdateException> { npcs.update(expectedVersion = 0, npc) }
        npcs.delete(npc.id)
        shouldThrow<StaleUpdateException> { npcs.update(expectedVersion = 1, npc) }
        npcs.find(npc.id) shouldBe null
    }
}
