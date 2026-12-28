package io.ogwars.cloud.api.auth.mfa

import io.ogwars.cloud.api.auth.AccountEvents
import io.ogwars.cloud.api.auth.HeldBackException
import io.ogwars.cloud.api.auth.login.LoginPages
import io.ogwars.cloud.api.web.ApiArea
import io.ogwars.cloud.domain.common.REDACTED
import io.ogwars.cloud.domain.store.ConflictException
import io.ogwars.cloud.domain.store.WebUserStore
import io.ogwars.cloud.domain.user.MfaRequirement
import io.swagger.v3.oas.annotations.Hidden
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpSession
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.FactorGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.savedrequest.RequestCache
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody
import java.time.Clock
import java.util.UUID

/**
 * The second step of a password login (D-0097): a TOTP code, or for an owner without a factor, setting one up. The
 * login pages (D-0212) render it; these endpoints take its forms and resume the app's authorization request.
 */
@Tag(name = ApiArea.SIGN_IN)
@Controller
@RequestMapping(MfaEndpoints.PATH)
class MfaEndpoints(
    private val requirements: MfaRequirements,
    private val totp: TotpService,
    private val users: WebUserStore,
    private val accounts: AccountEvents,
    private val clock: Clock,
    private val resumed: RequestCache,
) {
    private val contexts = HttpSessionSecurityContextRepository()

    @Hidden
    @PostMapping("/totp")
    fun verify(
        request: HttpServletRequest,
        response: HttpServletResponse,
        @RequestParam code: String,
    ) {
        val right =
            try {
                totp.verify(userId(), code)
            } catch (_: HeldBackException) {
                response.sendRedirect("$PATH?${LoginPages.HELD_BACK}")
                return
            }
        if (right) completeSecondFactor(request, response) else response.sendRedirect("$PATH?${LoginPages.REFUSED}")
    }

    /** An owner's pending authenticator secret; EnrollmentGate lets only logins that may enrol reach it. */
    @Operation(summary = "Get an owner's pending authenticator")
    @GetMapping("/totp-setup", produces = [MediaType.APPLICATION_JSON_VALUE])
    @ResponseBody
    fun setup(
        @Parameter(hidden = true) session: HttpSession,
    ): ResponseEntity<TotpSetup> {
        val user = users.find(userId())?.value ?: throw NoSuchElementException("Unknown user")
        val enrollment =
            try {
                totp.resumeOrStart(user, session.getAttribute(STARTED) as String?)
            } catch (_: ConflictException) {
                // They have an authenticator by now, such as from another tab.
                return ResponseEntity.status(HttpStatus.CONFLICT).build()
            }
        session.setAttribute(STARTED, enrollment.fingerprint)
        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore())
            .body(TotpSetup(enrollment.secret, enrollment.uri))
    }

    @Hidden
    @PostMapping("/totp-setup")
    fun confirmSetup(
        request: HttpServletRequest,
        response: HttpServletResponse,
        @RequestParam code: String,
    ) {
        val confirmed =
            try {
                totp.confirm(userId(), code)
            } catch (_: ConflictException) {
                // Another tab confirmed it: this login now owes a code from it, which the page asks for.
                response.sendRedirect(PATH)
                return
            }
        if (!confirmed) return response.sendRedirect("$PATH?${LoginPages.REFUSED}")
        accounts.authenticatorAdded(userId())
        completeSecondFactor(request, response)
    }

    /** Where the pages go once nothing is missing, such as after registering a passkey. */
    @Hidden
    @GetMapping("/continue")
    fun continueSignIn(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        if (requirements.of(login()) == MfaRequirement.NONE) {
            resume(request, response)
        } else {
            response.sendRedirect(PATH)
        }
    }

    // A new session id for the stronger login, then back to where the app's authorization request left off.
    private fun completeSecondFactor(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val login = login()
        val factor =
            FactorGrantedAuthority
                .withAuthority(MfaRequirements.TOTP_AUTHORITY)
                .issuedAt(clock.instant())
                .build()
        val stronger =
            UsernamePasswordAuthenticationToken.authenticated(
                login.principal ?: error("A login always has a principal"),
                null,
                login.authorities + factor,
            )
        stronger.details = login.details
        val context = SecurityContextHolder.createEmptyContext().apply { authentication = stronger }
        SecurityContextHolder.setContext(context)
        request.changeSessionId()
        contexts.saveContext(context, request, response)
        resume(request, response)
    }

    private fun resume(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val saved = resumed.getRequest(request, response)
        resumed.removeRequest(request, response)
        response.sendRedirect(saved?.redirectUrl ?: "/")
    }

    private fun login(): Authentication =
        SecurityContextHolder.getContext().authentication ?: error("The login chain requires a login")

    private fun userId(): UUID = UUID.fromString(login().name)

    companion object {
        const val PATH = "/login/mfa"

        /** Marks the enrollment a login session started. */
        private const val STARTED = "ogcloud.totp-enrollment"
    }
}

/** An authenticator secret to add, as text and as an `otpauth://` URI for a QR code. */
data class TotpSetup(
    val secret: String,
    val uri: String,
) {
    override fun toString() = "TotpSetup(secret=$REDACTED, uri=$REDACTED)"
}
