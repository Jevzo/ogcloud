package io.ogwars.cloud.controller.grpc

import io.ogwars.cloud.controller.config.GrpcTlsProperties
import io.ogwars.cloud.service.TestCertificate
import io.grpc.Grpc
import io.grpc.TlsServerCredentials
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.concurrent.ScheduledExecutorService
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

class RenewedCertificateTest {
    @TempDir
    private lateinit var directory: Path

    @Test
    fun `a running gRPC server shows new connections the certificate cert-manager renewed`() {
        val first = TestCertificate()
        val renewed = TestCertificate()
        val read = slot<Runnable>()
        val executor =
            mockk<ScheduledExecutorService> {
                every { scheduleWithFixedDelay(capture(read), any(), any(), any()) } returns mockk(relaxed = true)
            }
        mount(first, Instant.EPOCH.plusSeconds(1))
        val managers = RenewedCertificate(files(), executor).bundle().managers
        // As Spring Boot's server does it, once at the start.
        val server =
            Grpc
                .newServerBuilderForPort(
                    0,
                    TlsServerCredentials.newBuilder().keyManager(*managers.keyManagerFactory.keyManagers).build(),
                ).build()
                .start()
        try {
            shown(server.port) shouldBe first.parsed()

            mount(renewed, Instant.EPOCH.plusSeconds(2))
            read.captured.run()

            shown(server.port) shouldBe renewed.parsed()
        } finally {
            server.shutdownNow().awaitTermination()
        }
    }

    private fun files() = GrpcTlsProperties(directory.resolve("tls.crt"), directory.resolve("tls.key"))

    private fun mount(
        certificate: TestCertificate,
        at: Instant,
    ) = listOf(
        certificate.certificate to files().certificate,
        certificate.privateKey to files().privateKey,
    ).forEach { (from, to) ->
        Files.copy(from, to, REPLACE_EXISTING)
        Files.setLastModifiedTime(to, FileTime.from(at))
    }

    private fun shown(port: Int): Certificate {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(TrustEverybody), null)
        return (context.socketFactory.createSocket("localhost", port) as SSLSocket).use {
            it.sslParameters = it.sslParameters.apply { applicationProtocols = arrayOf("h2") }
            it.startHandshake()
            it.session.peerCertificates.first()
        }
    }

    private fun TestCertificate.parsed(): Certificate =
        Files.newInputStream(certificate).use { CertificateFactory.getInstance("X.509").generateCertificate(it) }

    private object TrustEverybody : X509TrustManager {
        override fun checkClientTrusted(
            chain: Array<X509Certificate>,
            type: String,
        ) = Unit

        override fun checkServerTrusted(
            chain: Array<X509Certificate>,
            type: String,
        ) = Unit

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
