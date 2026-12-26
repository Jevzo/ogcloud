package io.ogwars.cloud.api.auth

import io.ogwars.cloud.domain.common.sha256Hex
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.WebUser
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.Authentication
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

/**
 * Names the password a login was made with. A new password ends the user's logins, but one whose old password was still
 * being checked is stored only after that, so each carries this mark and is worth nothing once the password is another.
 */
object PasswordMark {
    private const val PREFIX = "PASSWORD_"
    private const val LENGTH = 16

    fun of(user: WebUser): GrantedAuthority = SimpleGrantedAuthority(PREFIX + sha256Hex(user.passwordHash).take(LENGTH))

    /** Logins made before there were marks carry none, and stay. */
    fun isOutdated(
        login: Authentication,
        user: WebUser,
    ): Boolean {
        val marks = login.authorities.filter { it.authority?.startsWith(PREFIX) == true }
        return marks.isNotEmpty() && of(user) !in marks
    }
}

/** Ends a login session whose password was replaced, before anything in the chain takes it for a login. */
class OutdatedLoginGate(
    private val users: WebUserStore,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val login = SecurityContextHolder.getContext().authentication
        val user =
            login
                ?.let { runCatching { UUID.fromString(it.name) }.getOrNull() }
                ?.let(users::find)
                ?.value
        if (login != null && user != null && PasswordMark.isOutdated(login, user)) {
            request.getSession(false)?.invalidate()
            SecurityContextHolder.clearContext()
        }
        chain.doFilter(request, response)
    }
}
