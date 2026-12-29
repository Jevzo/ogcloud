package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.moderation.CaseFile
import io.ogwars.cloud.domain.moderation.CaseFileType
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.privacy.Person
import io.ogwars.cloud.domain.punishment.Moderator
import io.ogwars.cloud.domain.store.CaseFileStore
import io.ogwars.cloud.domain.store.CaseStore
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.NewReport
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
class CaseFileStoreTest(
    @Autowired private val files: CaseFileStore,
    @Autowired private val cases: CaseStore,
    @Autowired private val players: PlayerStore,
    @Autowired private val pseudonyms: PseudonymStore,
) {
    private val steve = UUID.randomUUID()
    private val rita = UUID.randomUUID()
    private val alexId = UUID.randomUUID().toString()
    private val alex = Moderator(Actor(ActorType.USER, alexId), "Alex")
    private var ids = 0L

    @BeforeEach
    fun players() {
        mapOf(steve to "Steve", rita to "Rita").forEach { (uuid, name) ->
            players.recordSeen(uuid, name, NOW, PlayerRank(uuid, "default", null))
        }
    }

    @Test
    fun `a case's files come in the order they were added, and each can go by itself`() {
        val (first, second) = List(2) { add(caseAbout(steve)) }

        files.list(first.caseId) shouldContainExactly listOf(first, second)
        files.about(steve) shouldContainExactly listOf(first, second)
        files.about(rita).shouldBeEmpty()
        files.addedBy(alex.actor) shouldContainExactly listOf(first, second)
        files.addedBy(Actor(ActorType.PLAYER, alexId)).shouldBeEmpty()
        files.known(listOf(second.id, UUID.randomUUID())) shouldBe setOf(second.id)
        files.known(emptyList()) shouldBe emptySet()
        files.delete(first.id) shouldBe true
        files.delete(first.id) shouldBe false
        files.find(first.id) shouldBe null
        files.find(second.id) shouldBe second
    }

    @Test
    fun `a case takes only so many, and one that is gone none`() {
        val case = caseAbout(steve)
        add(case, most = 1)

        shouldThrow<ConflictException> { add(case, most = 1) }
        shouldThrow<NoSuchElementException> { add(UUID.randomUUID()) }
    }

    @Test
    fun `files go with their case, and forget who was erased`() {
        val about = add(caseAbout(rita), name = "Steve on lobby.png")
        add(caseAbout(steve))

        players.delete(steve)
        pseudonyms.pseudonymise(Person(steve.toString(), setOf("Steve")), "erased-1")
        pseudonyms.pseudonymise(Person(alexId, setOf("Alex")), "erased-2")

        files.about(steve).shouldBeEmpty()
        files.list(about.caseId).map { it.name to it.addedBy } shouldContainExactly
            listOf("erased-1 on lobby.png" to Moderator(Actor(ActorType.USER, "erased-2"), null))
    }

    private fun caseAbout(player: UUID) =
        cases.openAbout(player)?.id
            ?: cases
                .report(
                    id(),
                    player,
                    NewReport(
                        id(),
                        if (player ==
                            rita
                        ) {
                            steve
                        } else {
                            rita
                        },
                        "Cheating",
                        NOW,
                        null,
                    ),
                ).id

    private fun add(
        case: UUID,
        name: String = "fly.webm",
        most: Int = 20,
    ) = CaseFile(id(), case, name, CaseFileType.WEBM, 9_000_000_000, alex, NOW).also { files.add(it, most) }

    private fun id() = UUID(steve.mostSignificantBits, ++ids)
}
