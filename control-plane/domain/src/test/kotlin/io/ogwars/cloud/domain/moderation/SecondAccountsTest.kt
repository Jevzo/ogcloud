package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.punishment
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.Sharing
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.util.UUID

class SecondAccountsTest {
    private val steve = UUID(0, 1)
    private val alex = UUID(0, 2)
    private val rita = UUID(0, 3)
    private val running = mutableMapOf<UUID, Punishment>()
    private val accounts =
        SecondAccounts(
            mockk<AddressStore> {
                every { sharing(steve, 20) } returns listOf(Sharing(alex, "Alex", T0), Sharing(rita, "Rita", T0))
            },
            mockk<PunishmentStore> {
                every { running(any(), T0) } answers { listOfNotNull(this@SecondAccountsTest.running[firstArg()]) }
            },
            maxAccounts = 20,
        )

    private fun punish(
        player: UUID,
        kind: PunishmentKind,
    ) = punishment(kind, playerUuid = player).also { running[player] = it }

    @Test
    fun `players from one address are nobody's business while none of them is banned`() {
        punish(steve, PunishmentKind.MUTE)
        punish(alex, PunishmentKind.MUTE)

        accounts.of(steve, T0).shouldBeEmpty()
    }

    @Test
    fun `of an unbanned player only the banned ones show`() {
        val ban = punish(alex, PunishmentKind.BAN)

        accounts.of(steve, T0) shouldBe listOf(SecondAccount(alex, "Alex", T0, ban))
    }

    @Test
    fun `of a banned player everybody shows`() {
        punish(steve, PunishmentKind.BAN)
        val ban = punish(rita, PunishmentKind.BAN)

        accounts.of(steve, T0) shouldBe
            listOf(SecondAccount(alex, "Alex", T0, ban = null), SecondAccount(rita, "Rita", T0, ban))
    }
}
