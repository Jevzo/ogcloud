package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.punishment.Lift
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.punishment.PunishmentFilter
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.PunishmentTemplate
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.retention.RetentionKind
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.NameTakenException
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PseudonymStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.PunishmentTemplateStore
import io.ogwars.cloud.domain.store.RetentionStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.StaleUpdateException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.util.UUID

@PersistenceTest
class PunishmentStoreTest(
    @Autowired private val punishments: PunishmentStore,
    @Autowired private val templates: PunishmentTemplateStore,
    @Autowired private val players: PlayerStore,
    @Autowired private val pseudonyms: PseudonymStore,
    @Autowired private val retention: RetentionStore,
) {
    private val rita = UUID.randomUUID()
    private val moderatorId = UUID.randomUUID()
    private val alex = Moderator(Actor(ActorType.USER, moderatorId.toString()), "Alex")
    private val flood =
        PunishmentTemplate(
            UUID.randomUUID(),
            "Flood",
            PunishmentKind.MUTE,
            "<red>Too much: {reason}",
            listOf(Duration.ofHours(1), null),
        )
    private var ids = 0L

    @BeforeEach
    fun rita() {
        players.recordSeen(rita, "Rita", NOW, PlayerRank(rita, "default", null))
        templates.create(flood)
    }

    @Test
    fun `a template keeps its steps through edits`() {
        val renamed = flood.copy(name = "Flooding", message = null, steps = listOf(null, Duration.ofDays(3)))

        templates.find(flood.id) shouldBe Revisioned(flood, 0)
        templates.update(expectedVersion = 0, renamed)

        templates.findByName("fLOODING") shouldBe Revisioned(renamed, 1)
        shouldThrow<StaleUpdateException> { templates.update(expectedVersion = 0, flood) }
        templates.delete(flood.id)
        templates.find(flood.id) shouldBe null
    }

    @Test
    fun `a template cannot take another one's name, whatever its case`() {
        shouldThrow<NameTakenException> { templates.create(flood.copy(id = UUID.randomUUID(), name = "FLOOD")) }
    }

    @Test
    fun `a new network starts with some templates`() {
        templates
            .findAll()
            .map { it.value }
            .onEach { it.requireValid() }
            .map { it.name } shouldContainExactly
            listOf("Advertising", "Cheating", "Flood", "Griefing", "Insults", "Spam")
    }

    @Test
    fun `every time costs the next step, but for what was lifted`() {
        val first = byTemplate()
        punishments.lift(rita, PunishmentKind.MUTE, alex, NOW)
        val again = byTemplate()
        val second = byTemplate()

        listOf(first, again, second).map { it.template?.step } shouldBe listOf(1, 1, 2)
        listOf(first, again, second).map { it.endsAt } shouldBe
            listOf(NOW.plusSeconds(3600), NOW.plusSeconds(3600), null)
        second.number shouldBe first.number + 2
        second.message shouldBe flood.message
        second.playerName shouldBe "Rita"
        second.issuedBy shouldBe alex
    }

    @Test
    fun `an order that is delivered again punishes once`() {
        val id = nextId()

        val first = punishments.add(id, rita, alex, NOW, null) { ban(Duration.ofDays(1)) }
        val again = punishments.add(id, rita, alex, NOW, null) { ban(null) }

        again shouldBe first
        players.find(rita)?.rankVersion shouldBe 1
    }

    @Test
    fun `nobody punishes a player who was never here`() {
        shouldThrow<NoSuchElementException> {
            punishments.add(
                nextId(),
                UUID.randomUUID(),
                alex,
                NOW,
                null,
            ) { ban(null) }
        }
    }

    @Test
    fun `mutes and bans reach the nodes through the player's version, kicks do not`() {
        punishments.add(nextId(), rita, alex, NOW, null) { Sentence(PunishmentKind.KICK, "Rude", null) }
        players.find(rita)?.rankVersion shouldBe 0

        val banned = punishments.add(nextId(), rita, alex, NOW, null) { ban(null) }
        punishments.shorten(banned.id, NOW.plusSeconds(60), NOW)
        punishments.lift(rita, PunishmentKind.BAN, alex, NOW)
        punishments.lift(rita, PunishmentKind.BAN, alex, NOW.plusSeconds(1)) shouldBe 0

        players.find(rita)?.rankVersion shouldBe 3
    }

    @Test
    fun `lifting ends every running one of that kind`() {
        val short = punishments.add(nextId(), rita, alex, NOW, null) { ban(Duration.ofHours(1)) }
        val long = punishments.add(nextId(), rita, alex, NOW, null) { ban(null) }
        val muted = byTemplate()

        punishments.running(rita, NOW) shouldContainExactly listOf(short, long, muted)
        punishments.lift(rita, PunishmentKind.BAN, alex, NOW) shouldBe 2

        punishments.running(rita, NOW) shouldContainExactly listOf(muted)
        punishments.find(long.id)?.lift shouldBe Lift(NOW, alex)
    }

    @Test
    fun `a lift that is delivered again, or late, ends nothing newer`() {
        punishments.add(nextId(), rita, alex, NOW, null) { ban(null) }
        punishments.lift(rita, PunishmentKind.BAN, alex, NOW) shouldBe 1
        val newer = punishments.add(nextId(), rita, alex, NOW.plusSeconds(1), null) { ban(null) }

        punishments.lift(rita, PunishmentKind.BAN, alex, NOW) shouldBe 1

        punishments.running(rita, NOW.plusSeconds(1)) shouldContainExactly listOf(newer)
        players.find(rita)?.rankVersion shouldBe 3
    }

    @Test
    fun `a punishment only gets shorter`() {
        val banned = punishments.add(nextId(), rita, alex, NOW, null) { ban(Duration.ofHours(2)) }

        punishments.shorten(banned.id, NOW.plusSeconds(3600), NOW).endsAt shouldBe NOW.plusSeconds(3600)
        shouldThrow<ConflictException> { punishments.shorten(banned.id, NOW.plusSeconds(3601), NOW) }
        shouldThrow<ConflictException> {
            punishments.shorten(banned.id, NOW.plusSeconds(3500), now = NOW.plusSeconds(3600))
        }
    }

    @Test
    fun `the list narrows down to a player, a kind and what still runs`() {
        val steve = UUID.randomUUID()
        players.recordSeen(steve, "Steve", NOW, PlayerRank(steve, "default", null))
        val kicked =
            punishments.add(nextId(), rita, alex, NOW, null) { Sentence(PunishmentKind.KICK, "Rude", null) }
        val over = punishments.add(nextId(), rita, alex, NOW.minusSeconds(7200), null) { ban(Duration.ofHours(1)) }
        val muted = byTemplate()
        val banned = punishments.add(nextId(), steve, alex, NOW, null) { ban(null) }

        list(PunishmentFilter()) shouldContainExactly listOf(banned, muted, over, kicked)
        list(PunishmentFilter(playerUuid = rita)) shouldContainExactly listOf(muted, over, kicked)
        list(PunishmentFilter(kind = PunishmentKind.BAN)) shouldContainExactly listOf(banned, over)
        list(PunishmentFilter(running = true)) shouldContainExactly listOf(banned, muted)
        list(PunishmentFilter(namePrefix = "sT")) shouldContainExactly listOf(banned)
        list(PunishmentFilter(namePrefix = "_t")).shouldBeEmpty()
        list(PunishmentFilter(running = false)) shouldContainExactly listOf(over, kicked)
        list(PunishmentFilter(moderator = alex.actor)) shouldContainExactly listOf(banned, muted, over, kicked)
        list(PunishmentFilter(moderator = alex.actor.copy(id = "somebody else"))).shouldBeEmpty()
        punishments.list(PunishmentFilter(), NOW, before = muted.id, limit = 1) shouldContainExactly listOf(over)
    }

    @Test
    fun `an erasure leaves a running ban alone, until it is over`() {
        punishments.add(nextId(), rita, alex, NOW, null) { Sentence(PunishmentKind.KICK, "Rude", null) }
        val banned = punishments.add(nextId(), rita, alex, NOW, null) { ban(Duration.ofHours(1)) }
        val forGood = punishments.add(nextId(), rita, alex, NOW, null) { ban(null) }

        punishments.erase(rita, NOW) shouldBe 3
        players.delete(rita)

        punishments.running(rita, NOW).map { it.id to it.playerName } shouldContainExactly
            listOf(banned.id to null, forGood.id to null)
        due(NOW.plusSeconds(3600)) shouldBe 0
        due(NOW.plusSeconds(3601)) shouldBe 1
        punishments.lift(rita, PunishmentKind.BAN, alex, NOW)
        due(NOW.plusSeconds(1)) shouldBe 1
        list(PunishmentFilter()).shouldBeEmpty()
    }

    @Test
    fun `an erased moderator's punishments no longer name them`() {
        val banned = punishments.add(nextId(), rita, alex, NOW, null) { ban(null) }
        punishments.lift(rita, PunishmentKind.BAN, alex, NOW)

        pseudonyms.pseudonymise(Person(moderatorId.toString(), setOf("Alex")), "erased-1")

        val nobody = Moderator(Actor(ActorType.USER, "erased-1"), null)
        val stored = punishments.find(banned.id)
        stored?.issuedBy shouldBe nobody
        listOf(stored?.lift) shouldContain Lift(NOW, nobody)
    }

    @Test
    fun `an erased player is no longer named by what somebody else was punished for`() {
        val muted =
            punishments.add(nextId(), rita, alex, NOW, null) {
                Sentence(PunishmentKind.MUTE, "Insulted steve, not Steven", null)
            }

        pseudonyms.pseudonymise(Person(UUID.randomUUID().toString(), setOf("Steve")), "erased-2") shouldBe 1

        punishments.find(muted.id)?.reason shouldBe "Insulted erased-2, not Steven"
    }

    @Test
    fun `a template's name stays when somebody is erased who was called the same`() {
        val muted = byTemplate()

        pseudonyms.pseudonymise(Person(UUID.randomUUID().toString(), setOf(flood.name)), "erased-3") shouldBe 0

        punishments.find(muted.id)?.reason shouldBe flood.name
    }

    private fun list(filter: PunishmentFilter) = punishments.list(filter, NOW, before = null, limit = 10)

    private fun due(at: Instant): Int = retention.deleteOlderThan(RetentionKind.ERASED_PUNISHMENT, at, limit = 10)

    private fun byTemplate() = punishments.add(nextId(), rita, alex, NOW, flood.id) { flood.next(it, NOW).sentence }

    private fun ban(duration: Duration?) = Sentence(PunishmentKind.BAN, "Cheating", duration)

    /** In order, as the UUIDv7 of real ones. */
    private fun nextId() = UUID(0L, ++ids)
}
