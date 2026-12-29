package io.ogwars.cloud.api.moderation

import io.ogwars.cloud.apitest.ApiTest
import io.ogwars.cloud.apitest.OAuthHttp
import io.ogwars.cloud.apitest.TestUsers
import io.ogwars.cloud.domain.permission.PlayerRank
import io.ogwars.cloud.domain.punishment.MODERATOR
import io.ogwars.cloud.domain.punishment.PunishmentKind
import io.ogwars.cloud.domain.punishment.Sentence
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.store.AddressStore
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.PunishmentStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.BuiltInRole
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.security.crypto.password.PasswordEncoder
import java.util.UUID

/** Which players share an address with a banned one (D-0365). */
@ApiTest
class SecondAccountsTest(
    @LocalServerPort port: Int,
    @Autowired users: WebUserStore,
    @Autowired passwords: PasswordEncoder,
    @Autowired private val players: PlayerStore,
    @Autowired private val addresses: AddressStore,
    @Autowired private val punishments: PunishmentStore,
) {
    private val oauth = OAuthHttp(port)
    private val testUsers = TestUsers(users, passwords)
    private val moderator = testUsers.token(testUsers.create(BuiltInRole.MODERATOR.id))
    private val home = UUID.randomUUID().toString().toByteArray()
    private val rita = joined("Rita")
    private val nova = joined("Nova")

    private fun joined(name: String) =
        UUID.randomUUID().also {
            players.recordSeen(it, name, T0, PlayerRank(it, "default", null))
            addresses.record(it, home, T0)
        }

    @Test
    fun `an address says something only once one of its players is banned`() {
        listed(rita).shouldBeEmpty()

        punishments.add(UUID.randomUUID(), nova, MODERATOR, T0, null) {
            Sentence(PunishmentKind.BAN, "Cheating", null)
        }

        val banned = listed(rita).single()
        banned["playerName"] shouldBe "Nova"
        banned["joinedAt"] shouldBe T0.toString()
        (banned["ban"] as Map<*, *>)["reason"] shouldBe "Cheating"
        val other = listed(nova).single()
        other["playerUuid"] shouldBe rita.toString()
        other["ban"] shouldBe null
    }

    private fun listed(player: UUID) =
        oauth.jsonList(oauth.call("GET", "/api/v1/players/$player/second-accounts", moderator)).map { it as Map<*, *> }
}
