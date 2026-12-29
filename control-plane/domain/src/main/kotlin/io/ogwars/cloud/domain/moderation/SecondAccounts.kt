package io.ogwars.cloud.domain.moderation

import io.ogwars.cloud.domain.punishment.Punishment
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.inForce
import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.PunishmentStore
import java.time.Instant
import java.util.UUID

/** Somebody who joined from an address another player joined from as well. */
data class SecondAccount(
    val playerUuid: UUID,
    val playerName: String,
    /** When they last joined from it. */
    val joinedAt: Instant,
    /** What keeps them out now. */
    val ban: Punishment?,
)

/** Players from the same address, but only where one of the two is banned (D-0365). */
class SecondAccounts(
    private val addresses: AddressStore,
    private val punishments: PunishmentStore,
    /** An address of more accounts says nothing about any of them, as a school's. */
    private val maxAccounts: Int,
) {
    init {
        require(maxAccounts > 1) { "maxAccounts must be at least 2" }
    }

    fun of(
        playerUuid: UUID,
        now: Instant,
    ): List<SecondAccount> {
        val others =
            addresses.sharing(playerUuid, maxAccounts).map {
                SecondAccount(it.playerUuid, it.playerName, it.joinedAt, banOf(it.playerUuid, now))
            }
        return if (others.any { it.ban == null } && banOf(playerUuid, now) == null) {
            others.filter { it.ban != null }
        } else {
            others
        }
    }

    private fun banOf(
        playerUuid: UUID,
        now: Instant,
    ) = punishments.running(playerUuid, now).inForce(PunishmentKind.BAN, now)
}
