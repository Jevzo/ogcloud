package io.ogwars.cloud.api.auth.users

import io.ogwars.cloud.api.audit.CurrentActor
import io.ogwars.cloud.api.auth.Logins
import io.ogwars.cloud.api.auth.TokenClaims
import io.ogwars.cloud.api.auth.UserPermissions
import io.ogwars.cloud.api.auth.mfa.PasskeyManagement
import io.ogwars.cloud.api.auth.mfa.PasskeyView
import io.ogwars.cloud.api.auth.mfa.TotpEnrollment
import io.ogwars.cloud.api.auth.mfa.TotpService
import io.ogwars.cloud.api.link.MinecraftLinks
import io.ogwars.cloud.api.web.AnyCaller
import io.ogwars.cloud.api.web.ApiArea
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = ApiArea.ACCOUNT)
@RestController
@RequestMapping("/api/v1/me")
class MeController(
    private val users: UserManagement,
    private val views: UserViews,
    private val permissions: UserPermissions,
    private val totp: TotpService,
    private val passkeys: PasskeyManagement,
    private val logins: Logins,
    private val links: MinecraftLinks,
    private val actors: CurrentActor,
) {
    @Operation(summary = "Get your own profile")
    @AnyCaller
    @GetMapping
    fun get(): MeView {
        val user = users.self(actors.current())
        return MeView(
            user.id,
            user.username,
            user.email,
            user.roleId,
            views.roleName(user),
            permissions.of(user).map { it.scope }.sorted(),
            permissions.lacksLink(user),
            user.linkedPlayerUuid,
            views.linkedPlayerName(user),
            totp.isEnrolled(user.id),
        )
    }

    /** Sends a code to the player in game; the player must be online (D-0106). */
    @Operation(summary = "Send a link code into the game", description = "You have to be online.")
    @AnyCaller
    @PostMapping("/minecraft-link")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun requestMinecraftLink(
        @RequestBody request: MinecraftLinkRequest,
    ) {
        val actor = actors.current()
        links.request(actor, users.self(actor).id, request.playerName)
    }

    /** One try per code. Permissions that depend on the link need a new access token. */
    @Operation(summary = "Link your Minecraft account with the code", description = "A code allows one try.")
    @AnyCaller
    @PostMapping("/minecraft-link/confirm")
    fun confirmMinecraftLink(
        @RequestBody request: MinecraftLinkConfirmation,
    ): MeView {
        links.confirm(users.self(actors.current()).id, request.code)
        return get()
    }

    @Operation(summary = "Remove your Minecraft link")
    @AnyCaller
    @DeleteMapping("/minecraft-link")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unlinkMinecraft() {
        val actor = actors.current()
        links.unlink(actor, users.self(actor).id)
    }

    /** Starts adding an authenticator app with the current password (D-0224); confirm it with a first code (D-0097). */
    @Operation(summary = "Start adding an authenticator")
    @AnyCaller
    @PostMapping("/totp")
    fun startTotp(
        @RequestBody request: CurrentPasswordRequest,
    ): TotpEnrollment = totp.startEnrollment(users.withOwnPassword(actors.current(), request.password))

    @Operation(summary = "Confirm the authenticator with its first code")
    @AnyCaller
    @PostMapping("/totp/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun confirmTotp(
        @RequestBody request: TotpCodeRequest,
    ) = require(totp.confirm(users.self(actors.current()).id, request.code)) { "Wrong code" }

    /** Needs a current code from the authenticator (D-0108). */
    @Operation(summary = "Remove the authenticator", description = "Needs a current code from it.")
    @AnyCaller
    @DeleteMapping("/totp")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removeTotp(
        @RequestBody request: TotpCodeRequest,
    ) = totp.remove(users.self(actors.current()), request.code)

    @Operation(summary = "List your passkeys")
    @AnyCaller
    @GetMapping("/passkeys")
    fun listPasskeys(): List<PasskeyView> = passkeys.list(actors.current())

    @Operation(summary = "Rename a passkey")
    @AnyCaller
    @PutMapping("/passkeys/{id}")
    fun renamePasskey(
        @PathVariable id: String,
        @RequestBody request: PasskeyRename,
    ): PasskeyView = passkeys.rename(actors.current(), id, request.label)

    /** Needs the current password (D-0217); an owner keeps a second factor (D-0097). */
    @Operation(summary = "Remove a passkey", description = "Needs your current password.")
    @AnyCaller
    @DeleteMapping("/passkeys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removePasskey(
        @PathVariable id: String,
        @RequestBody request: CurrentPasswordRequest,
    ) = passkeys.remove(actors.current(), id, request.password)

    @Operation(summary = "List the devices you are signed in on")
    @AnyCaller
    @GetMapping("/logins")
    fun listLogins(
        @AuthenticationPrincipal token: Jwt,
    ): List<LoginView> {
        val current = token.getClaimAsString(TokenClaims.LOGIN_CLAIM)
        return logins.signedIn(users.self(actors.current()).id).map { LoginView.of(it, it.id == current) }
    }

    /** Signs that device out and ends the user's sign-in sessions; it signs in again with its credentials. */
    @Operation(summary = "Sign a device out")
    @AnyCaller
    @DeleteMapping("/logins/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun revokeLogin(
        @PathVariable id: String,
    ) {
        if (!logins.revoke(users.self(actors.current()).id, id)) throw NoSuchElementException("No such login")
    }

    @Operation(summary = "Change your password")
    @AnyCaller
    @PutMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun changePassword(
        @RequestBody request: ChangePasswordRequest,
    ) = users.changeOwnPassword(actors.current(), request.currentPassword, request.newPassword)
}
