package io.ogwars.cloud.persistence

import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.retention.RetentionKind
import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.JoinedAddress
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.RetentionStore
import io.ogwars.cloud.domain.store.Sharing
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.util.UUID

@PersistenceTest
class AddressStoreTest(
    @Autowired private val addresses: AddressStore,
    @Autowired private val players: PlayerStore,
    @Autowired private val retention: RetentionStore,
) {
    private val steve = joined("Steve")
    private val alex = joined("Alex")
    private val home = byteArrayOf(1, 2, 3)
    private val school = byteArrayOf(4, 5, 6)

    @Test
    fun `players who joined from the same place are found, the latest first`() {
        val rita = joined("Rita")
        val nova = joined("Nova")
        addresses.record(steve, home, NOW)
        addresses.record(steve, school, NOW.plusSeconds(1))
        addresses.record(alex, home, NOW)
        addresses.record(alex, school, NOW.plusSeconds(2))
        addresses.record(rita, school, NOW.plusSeconds(3))
        addresses.record(nova, byteArrayOf(7), NOW)

        addresses.sharing(steve, MANY) shouldContainExactly
            listOf(Sharing(rita, "Rita", NOW.plusSeconds(3)), Sharing(alex, "Alex", NOW.plusSeconds(2)))
        addresses.sharing(nova, MANY).shouldBeEmpty()
        // Three share the school, which is more than two.
        addresses.sharing(steve, 2) shouldContainExactly listOf(Sharing(alex, "Alex", NOW))
    }

    @Test
    fun `each place is kept once, with the last time from there, until it is too old`() {
        addresses.record(steve, home, NOW)
        addresses.record(steve, school, NOW)
        addresses.record(steve, home, NOW.plusSeconds(1))

        addresses.of(steve) shouldContainExactly
            listOf(JoinedAddress("010203", NOW.plusSeconds(1)), JoinedAddress("040506", NOW))
        retention.deleteOlderThan(RetentionKind.ADDRESS, NOW.plusSeconds(1), MANY)
        addresses.of(steve) shouldContainExactly listOf(JoinedAddress("010203", NOW.plusSeconds(1)))
    }

    @Test
    fun `nothing is kept of whoever has no record, or whose record goes`() {
        val stranger = UUID.randomUUID()
        addresses.record(stranger, home, NOW)
        addresses.record(steve, home, NOW)
        players.delete(steve)

        addresses.of(stranger).shouldBeEmpty()
        addresses.of(steve).shouldBeEmpty()
    }

    private fun joined(name: String): UUID =
        UUID.randomUUID().also {
            players.recordSeen(
                it,
                name,
                NOW - Duration.ofDays(1),
                PlayerRank(it, "default", null),
            )
        }

    private companion object {
        const val MANY = 100
    }
}
