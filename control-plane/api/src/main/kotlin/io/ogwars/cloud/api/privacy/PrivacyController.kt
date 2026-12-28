package io.ogwars.cloud.api.privacy

import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.audit.NotAudited
import io.ogwars.cloud.api.privacy.Privacy.Companion.ERASURE
import io.ogwars.cloud.api.privacy.Privacy.Companion.PLAYER
import io.ogwars.cloud.api.privacy.Privacy.Companion.PRIVACY
import io.ogwars.cloud.api.privacy.Privacy.Companion.USER
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.api.web.OWNERS_AMONG_THEMSELVES
import io.ogwars.cloud.api.web.Requires
import io.ogwars.cloud.domain.user.ApiPermission
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Export and erasure of personal data (D-0049, D-0107); the service writes the audit entries itself. */
@Tag(name = ApiArea.PRIVACY)
@RestController
@RequestMapping(PRIVACY)
class PrivacyController(
    private val privacy: Privacy,
    private val actors: CurrentActor,
) {
    @Operation(summary = "Export what is stored about a player")
    @Requires(ApiPermission.PRIVACY_EXPORT)
    @GetMapping(PLAYER)
    fun exportPlayer(
        @PathVariable uuid: UUID,
    ): PlayerExport = privacy.exportPlayer(actors.current(), uuid)

    /** 409 while the player is online. */
    @Operation(summary = "Erase a player", description = "Refused while they are online.")
    @Requires(ApiPermission.PRIVACY_ERASE)
    @NotAudited
    @PostMapping(PLAYER + ERASURE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun erasePlayer(
        @PathVariable uuid: UUID,
    ) = privacy.erasePlayer(actors.current(), uuid)

    @Operation(summary = "Export what is stored about a user")
    @Requires(ApiPermission.PRIVACY_EXPORT)
    @GetMapping(USER)
    fun exportUser(
        @PathVariable id: UUID,
    ): UserExport = privacy.exportUser(actors.current(), id)

    @Operation(summary = "Erase a user", description = OWNERS_AMONG_THEMSELVES)
    @Requires(ApiPermission.PRIVACY_ERASE)
    @NotAudited
    @PostMapping(USER + ERASURE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun eraseUser(
        @PathVariable id: UUID,
    ) = privacy.eraseUser(actors.current(), id)
}
