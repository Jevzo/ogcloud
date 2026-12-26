package io.ogwars.cloud.api.templates

import io.ogwars.cloud.api.web.DownloadFailedException
import io.ogwars.cloud.api.web.Tickets
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.store.OneTimeKind
import io.ogwars.cloud.domain.template.TemplateKeys
import io.ogwars.cloud.domain.template.TemplateSource
import io.ogwars.cloud.domain.template.TemplateVersion
import io.kotest.assertions.throwables.shouldThrow
import io.mockk.every
import io.mockk.mockk
import org.apache.catalina.connector.ClientAbortException
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletResponse
import java.io.IOException
import java.time.Instant
import java.util.UUID

class TemplateDownloadControllerTest {
    private val templates = mockk<Templates>()
    private val tickets = mockk<Tickets>()
    private val downloads = TemplateDownloadController(templates, tickets)

    init {
        val id = UUID.randomUUID()
        val group = GroupId("smp")
        every { tickets.redeem(OneTimeKind.TEMPLATE_DOWNLOAD, "ticket") } returns id.toString()
        every { templates.version(id) } returns
            TemplateVersion(
                id,
                group,
                TemplateKeys.of(group, id),
                "a".repeat(64),
                1,
                TemplateSource.PUSH,
                Actor.system("test"),
                Instant.EPOCH,
            )
    }

    // Tomcat would log each one as an error of the API's.
    @Test
    fun `a download that its browser cancels is no failure`() {
        every { templates.download(any(), any()) } throws ClientAbortException(IOException("Broken pipe"))

        downloads.get("ticket", MockHttpServletResponse())
    }

    @Test
    fun `one that storage breaks off is`() {
        every { templates.download(any(), any()) } throws IOException("Connection reset")

        shouldThrow<DownloadFailedException> { downloads.get("ticket", MockHttpServletResponse()) }
    }
}
