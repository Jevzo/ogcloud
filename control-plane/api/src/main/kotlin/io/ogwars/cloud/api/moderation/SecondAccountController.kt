package io.ogwars.cloud.api.moderation

import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.live.PLAYERS_PATH
import io.ogwars.cloud.api.punishments.ActingModerators
import io.ogwars.cloud.api.punishments.PunishmentView
import io.ogwars.cloud.api.punishments.toView
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.moderation.SecondAccount
import io.ogwars.cloud.domain.moderation.SecondAccounts
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class SecondAccountView(
    val playerUuid: UUID,
    val playerName: String,
    @field:Schema(description = "When they last joined from the shared address")
    val joinedAt: Instant,
    /** What keeps them out now. */
    val ban: PunishmentView?,
)

private fun SecondAccount.toView(
    now: Instant,
    viewer: UUID?,
) = SecondAccountView(playerUuid, playerName, joinedAt, ban?.toView(now, viewer))

@Tag(name = ApiArea.MODERATION)
@RestController
@RequestMapping("$PLAYERS_PATH/{uuid}/second-accounts")
class SecondAccountController(
    private val accounts: SecondAccounts,
    private val moderators: ActingModerators,
    private val actors: CurrentActor,
    private val clock: Clock,
) {
    @Operation(
        summary = "List who joined from the same address as a player",
        description =
            "Only where one of the two is banned: of a banned player everybody, of another one the banned ones. " +
                "People in one household, school or mobile network share an address, so it proves nothing by itself. " +
                "Left out are addresses nobody joined from lately and those of more accounts than the network's " +
                "limit, 30 days and 20 unless set otherwise; nobody is listed where second accounts are switched off.",
    )
    @Requires(ApiPermission.MODERATION_READ)
    @GetMapping
    fun list(
        @PathVariable uuid: UUID,
    ): List<SecondAccountView> {
        val now = clock.instant()
        val viewer = moderators.caller(actors.current()).player
        return accounts.of(uuid, now).map { it.toView(now, viewer) }
    }
}
