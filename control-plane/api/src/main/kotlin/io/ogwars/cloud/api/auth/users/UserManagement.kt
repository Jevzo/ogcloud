package io.ogwars.cloud.api.auth.users

import io.ogwars.cloud.api.auth.Logins
import io.ogwars.cloud.api.auth.Owners
import io.ogwars.cloud.api.auth.SignInAccount
import io.ogwars.cloud.api.auth.SignInGuard
import io.ogwars.cloud.api.auth.SignInSecret
import io.ogwars.cloud.api.auth.UserPermissions
import io.ogwars.cloud.api.auth.hash
import io.ogwars.cloud.api.auth.mfa.Passkeys
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.audit.ActorType
import io.ogwars.cloud.domain.common.IdGenerator
import io.ogwars.cloud.domain.store.PseudonymStore
import io.ogwars.cloud.domain.store.Revisioned
import io.ogwars.cloud.domain.store.RoleStore
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.AccountNames
import io.ogwars.cloud.domain.user.PasswordPolicy
import io.ogwars.cloud.domain.user.WebUser
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.util.UUID

/**
 * Dashboard users (D-0094): roles are assigned by owners, and every change that matters ends the user's logins in
 * the same transaction, so a change never commits while the old logins live on.
 */
@Service
class UserManagement(
    private val users: WebUserStore,
    private val roles: RoleStore,
    private val owners: Owners,
    private val permissions: UserPermissions,
    private val passwords: PasswordEncoder,
    private val logins: Logins,
    private val passkeys: Passkeys,
    private val pseudonyms: PseudonymStore,
    private val signIns: SignInGuard,
    private val ids: IdGenerator,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    fun list(
        after: UUID?,
        limit: Int,
    ): List<Revisioned<WebUser>> = users.list(after, limit)

    fun get(id: UUID): Revisioned<WebUser> = users.find(id) ?: throw NoSuchElementException("User $id does not exist")

    fun create(
        actor: Actor,
        username: String,
        email: String,
        password: String,
        roleId: String,
    ): Revisioned<WebUser> {
        owners.requireOwner(actor)
        requireRole(roleId)
        PasswordPolicy.validate(password)
        val user =
            WebUser(
                ids.next(),
                AccountNames.username(username),
                AccountNames.email(email),
                passwords.hash(password),
                roleId,
                clock.instant(),
            )
        users.create(user)
        return get(user.id)
    }

    fun update(
        actor: Actor,
        id: UUID,
        expectedVersion: Long,
        username: String,
        email: String,
        roleId: String,
        enabled: Boolean,
    ): Revisioned<WebUser> {
        val current = get(id).value
        owners.requireMayManage(actor, current)
        if (roleId != current.roleId) {
            owners.requireOwner(actor)
            requireRole(roleId)
        }
        transactions.executeWithoutResult {
            users.update(
                expectedVersion,
                current.copy(
                    username = AccountNames.username(username),
                    email = AccountNames.email(email),
                    roleId = roleId,
                    enabled = enabled,
                ),
            )
            if (roleId != current.roleId || enabled != current.enabled) logins.revokeUser(id)
        }
        return get(id)
    }

    /** Whoever sets a password can sign in with it, so the user may hold nothing that [granted] lacks (D-0304). */
    fun resetPassword(
        actor: Actor,
        granted: Set<String>,
        id: UUID,
        password: String,
    ) {
        // The account page asks for the current one, so that a stolen access token is not enough (D-0329).
        if (actor.type == ActorType.USER && actor.id == id.toString()) {
            throw AccessDeniedException("Change your own password on the account page")
        }
        val user = get(id).value
        owners.requireMayManage(actor, user)
        if (permissions.ofRole(user.roleId).any { it.scope !in granted }) {
            throw AccessDeniedException("Only owners reset the password of someone who may do more than you")
        }
        setPassword(id, password)
    }

    fun changeOwnPassword(
        actor: Actor,
        currentPassword: String,
        newPassword: String,
    ) {
        setPassword(withOwnPassword(actor, currentPassword).id, newPassword)
    }

    /** The caller's account, once the password they gave matches (D-0217). */
    fun withOwnPassword(
        actor: Actor,
        password: String,
    ): WebUser {
        val user = self(actor)
        val right =
            signIns.check(
                SignInAccount.of(user.id),
                SignInSecret.PASSWORD,
            ) { passwords.matches(password, user.passwordHash) }
        require(right) { "The current password is wrong" }
        return user
    }

    fun revokeLogins(
        actor: Actor,
        id: UUID,
    ) {
        owners.requireMayManage(actor, get(id).value)
        logins.revokeUser(id)
    }

    fun delete(
        actor: Actor,
        id: UUID,
    ) {
        owners.requireMayManage(actor, get(id).value)
        transactions.executeWithoutResult {
            users.delete(id)
            passkeys.deleteAll(id)
            logins.revokeUser(id)
            pseudonyms.forgetName(Actor(ActorType.USER, id.toString()))
        }
    }

    /** The signed-in user; machine clients have no profile. */
    fun self(actor: Actor): WebUser {
        if (actor.type != ActorType.USER) throw AccessDeniedException("Only users have a profile")
        return get(UUID.fromString(actor.id)).value
    }

    private fun setPassword(
        id: UUID,
        password: String,
    ) {
        PasswordPolicy.validate(password)
        transactions.executeWithoutResult {
            users.setPasswordHash(id, passwords.hash(password))
            logins.revokeUser(id)
        }
    }

    private fun requireRole(roleId: String) {
        roles.find(roleId) ?: throw IllegalArgumentException("Role $roleId does not exist")
    }
}
