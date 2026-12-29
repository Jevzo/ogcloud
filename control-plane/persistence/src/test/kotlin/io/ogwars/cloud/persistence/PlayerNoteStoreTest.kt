package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.moderation.PlayerNote
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.privacy.FormerName
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.store.Mention
import io.ogwars.cloud.domain.store.MentionPlace
import io.ogwars.cloud.domain.store.PlayerNoteStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PseudonymStore
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

@PersistenceTest
class PlayerNoteStoreTest(
    @Autowired private val notes: PlayerNoteStore,
    @Autowired private val players: PlayerStore,
    @Autowired private val pseudonyms: PseudonymStore,
) {
    private val rita = UUID.randomUUID()
    private val steve = UUID.randomUUID()
    private val alexId = UUID.randomUUID().toString()
    private val alex = Moderator(Actor(ActorType.USER, alexId), "Alex")
    private var ids = 0L

    @BeforeEach
    fun players() {
        players.recordSeen(rita, "Rita", NOW, PlayerRank(rita, "default", null))
        players.recordSeen(steve, "Steve", NOW, PlayerRank(steve, "default", null))
    }

    @Test
    fun `a player's notes come newest first, and each can go by itself`() {
        val first = write(rita, "Says it was their brother")
        val second = write(rita, "Asked for a second chance")
        val other = write(steve, "Helps new players")

        notes.list(rita) shouldContainExactly listOf(second, first)
        notes.list(rita, limit = 1) shouldContainExactly listOf(second)
        notes.writtenBy(alex.actor) shouldContainExactly listOf(other, second, first)
        notes.delete(steve, first.id) shouldBe false
        notes.delete(rita, first.id) shouldBe true
        notes.list(rita) shouldContainExactly listOf(second)
    }

    @Test
    fun `nobody writes about somebody who was never here`() {
        shouldThrow<NoSuchElementException> { write(UUID.randomUUID(), "Who?") }
    }

    @Test
    fun `an erased player's notes go with them, and other players' notes forget their name`() {
        write(rita, "Rude")
        write(steve, "Plays with rita, never with Ritas brother")

        players.delete(rita)
        pseudonyms.pseudonymise(Person(rita.toString(), setOf("Rita")), "erased-1")

        notes.list(rita).shouldBeEmpty()
        notes.list(steve).map { it.text } shouldContainExactly
            listOf("Plays with erased-1, never with Ritas brother")
    }

    @Test
    fun `a note is about somebody under the name they had when it was written`() {
        val before = write(steve, "Plays with Rita")
        val rita = Person(rita.toString(), setOf("Lumi"), listOf(FormerName("Rita", usedUntil = NOW.plusSeconds(1))))
        val sinceThen = Person(rita.identifier, rita.names, listOf(FormerName("Rita", usedUntil = NOW)))

        pseudonyms.mentions(rita) shouldContainExactly
            listOf(Mention(before.id, MentionPlace.NOTE, "Plays with Rita", NOW))
        pseudonyms.mentions(sinceThen).shouldBeEmpty()
        pseudonyms.pseudonymise(sinceThen, "erased-3") shouldBe 0
        pseudonyms.pseudonymise(rita, "erased-3") shouldBe 1
        notes.list(steve).single().text shouldBe "Plays with erased-3"
    }

    @Test
    fun `an erased moderator's notes no longer name them`() {
        write(steve, "Rude")

        pseudonyms.pseudonymise(Person(alexId, setOf("Alex")), "erased-2")

        notes.list(steve).single().writtenBy shouldBe Moderator(Actor(ActorType.USER, "erased-2"), null)
    }

    private fun write(
        player: UUID,
        text: String,
    ) = PlayerNote(UUID(0, ++ids), player, text, alex, NOW).also(notes::add)
}
