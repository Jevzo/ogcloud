package io.ogwars.cloud.api.auth

import io.kotest.assertions.throwables.shouldThrow
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import java.net.URI
import java.nio.file.Path

class FirstPartyClientsTest {
    private val clients = mockk<RegisteredClientRepository>(relaxed = true)
    private val logins = mockk<Logins>(relaxed = true)

    @Test
    fun `a client that another replica registers at the same moment is updated`() {
        // Spring's own check finds the other replica's row first, and does not call it a duplicate key.
        every { clients.save(match { it.id == FirstPartyClients.WEB }) } throws
            IllegalArgumentException("Registered client must be unique") andThen Unit

        start(grafana = null)

        verify(exactly = 2) { clients.save(match { it.id == FirstPartyClients.WEB }) }
    }

    @Test
    fun `a client that cannot be registered fails the start`() {
        every { clients.save(any()) } throws IllegalStateException("The database is away")
        every { clients.findById(any()) } returns null

        shouldThrow<IllegalStateException> { start(grafana = null) }
    }

    @Test
    fun `an empty setup token stops the start`() {
        shouldThrow<IllegalArgumentException> { properties(grafana = null).copy(setupToken = " ") }
    }

    @Test
    fun `Grafana's client goes once monitoring is off`() {
        start(AuthProperties.Grafana(URI("https://grafana.example.com/login/generic_oauth"), "secret"))
        verify(exactly = 0) { logins.removeClient(any()) }

        start(grafana = null)
        verify(exactly = 1) { logins.removeClient(FirstPartyClients.GRAFANA) }
    }

    private fun start(grafana: AuthProperties.Grafana?) =
        FirstPartyClients(clients, properties(grafana), Passwords.encoder(), logins)
            .run(DefaultApplicationArguments())

    private fun properties(grafana: AuthProperties.Grafana?) =
        AuthProperties(
            issuer = URI("https://cloud.example.com"),
            signing = AuthProperties.Signing(Path.of("keys"), "k1"),
            totp = AuthProperties.Totp(emptyMap(), "k1"),
            clients = AuthProperties.Clients(grafana = grafana),
        )
}
