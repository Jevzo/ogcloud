package io.ogwars.cloud.api.auth.users

import io.ogwars.cloud.api.auth.SignedInLogin
import io.ogwars.cloud.domain.common.REDACTED
import io.ogwars.cloud.domain.store.PlayerStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.RoleStore
import io.ogwars.cloud.domain.user.AccountNames
import io.ogwars.cloud.domain.user.PasswordPolicy
import io.ogwars.cloud.domain.user.WebUser
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

data class UserView(
    val id: UUID,
    val username: String,
    val email: String,
    val roleId: String,
    val roleName: String,
    val enabled: Boolean,
    val linkedPlayerUuid: UUID?,
    /** The linked account's current Minecraft name (D-0106). */
    val linkedPlayerName: String?,
    val createdAt: Instant,
    /** When they last signed in to an app; null before the first time (D-0329). */
    val lastLoginAt: Instant?,
    /** Present it when updating; a stale one is refused with 409 (D-0069). */
    val version: Long,
)

/** Users with what their role and their linked account are called. */
@Component
class UserViews(
    private val roles: RoleStore,
    private val players: PlayerStore,
) {
    fun roleName(user: WebUser): String = roles.find(user.roleId)?.value?.name ?: user.roleId

    fun linkedPlayerName(user: WebUser): String? = user.linkedPlayerUuid?.let { players.find(it)?.name }

    fun of(user: Revisioned<WebUser>): UserView = of(listOf(user)).single()

    fun of(users: List<Revisioned<WebUser>>): List<UserView> {
        val roleNames = roles.findAll().associate { it.value.id to it.value.name }
        val playerNames = players.names(users.mapNotNull { it.value.linkedPlayerUuid })
        return users.map { (user, version) ->
            UserView(
                user.id,
                user.username,
                user.email,
                user.roleId,
                // A role that went between the two reads.
                roleNames[user.roleId] ?: user.roleId,
                user.enabled,
                user.linkedPlayerUuid,
                user.linkedPlayerUuid?.let(playerNames::get),
                user.createdAt,
                user.lastLoginAt,
                version,
            )
        }
    }
}

data class CreateUserRequest(
    @field:Schema(minLength = AccountNames.MIN_USERNAME, maxLength = AccountNames.MAX_USERNAME)
    val username: String,
    @field:Schema(minLength = 1, maxLength = AccountNames.MAX_EMAIL)
    val email: String,
    @field:Schema(minLength = PasswordPolicy.MIN_LENGTH)
    val password: String,
    val roleId: String,
) {
    override fun toString() = "CreateUserRequest(username=$username, email=$email, password=$REDACTED, roleId=$roleId)"
}

data class UpdateUserRequest(
    @field:Schema(minLength = AccountNames.MIN_USERNAME, maxLength = AccountNames.MAX_USERNAME)
    val username: String,
    @field:Schema(minLength = 1, maxLength = AccountNames.MAX_EMAIL)
    val email: String,
    val roleId: String,
    val enabled: Boolean,
    val version: Long,
)

data class PasswordRequest(
    @field:Schema(minLength = PasswordPolicy.MIN_LENGTH)
    val password: String,
) {
    override fun toString() = "PasswordRequest(password=$REDACTED)"
}

data class ChangePasswordRequest(
    val currentPassword: String,
    @field:Schema(minLength = PasswordPolicy.MIN_LENGTH)
    val newPassword: String,
) {
    override fun toString() = "ChangePasswordRequest(currentPassword=$REDACTED, newPassword=$REDACTED)"
}

data class MeView(
    val id: UUID,
    val username: String,
    val email: String,
    val roleId: String,
    /** Also for whoever may not read the roles (D-0377). */
    val roleName: String,
    /** What the user may do now; empty while a required Minecraft link is missing (D-0094). */
    val permissions: List<String>,
    /** The network asks for a linked Minecraft account, and the user has none: that is why they may do nothing. */
    val minecraftLinkMissing: Boolean,
    val linkedPlayerUuid: UUID?,
    val linkedPlayerName: String?,
    val totpEnabled: Boolean,
)

data class PasskeyRename(
    @field:Schema(minLength = 1, maxLength = AccountNames.MAX_NAME)
    val label: String,
)

/** The caller's current password, which a change to their second factors needs (D-0217, D-0224). */
data class CurrentPasswordRequest(
    val password: String,
) {
    override fun toString() = "CurrentPasswordRequest(password=$REDACTED)"
}

/** One of the caller's sign-ins; [current] marks the one whose token made this request (D-0221). */
data class LoginView(
    val id: String,
    val clientId: String,
    val signedInAt: Instant,
    val lastActiveAt: Instant,
    val expiresAt: Instant,
    val current: Boolean,
) {
    companion object {
        fun of(
            login: SignedInLogin,
            current: Boolean,
        ) = LoginView(login.id, login.clientId, login.signedInAt, login.lastActiveAt, login.expiresAt, current)
    }
}

data class TotpCodeRequest(
    val code: String,
)

data class SetupStatus(
    val pending: Boolean,
)

data class SetupRequest(
    val setupToken: String,
    @field:Schema(minLength = 1, maxLength = AccountNames.MAX_EMAIL)
    val email: String,
    @field:Schema(minLength = AccountNames.MIN_USERNAME, maxLength = AccountNames.MAX_USERNAME)
    val username: String,
    @field:Schema(minLength = PasswordPolicy.MIN_LENGTH)
    val password: String,
) {
    override fun toString() = "SetupRequest(setupToken=$REDACTED, username=$username, email=$email, password=$REDACTED)"
}

data class MinecraftLinkRequest(
    val playerName: String,
)

data class MinecraftLinkConfirmation(
    val code: String,
)
