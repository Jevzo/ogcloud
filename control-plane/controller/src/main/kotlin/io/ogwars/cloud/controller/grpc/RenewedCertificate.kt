package io.ogwars.cloud.controller.grpc

import io.ogwars.cloud.controller.config.GrpcTlsProperties
import io.grpc.util.AdvancedTlsX509KeyManager
import org.springframework.boot.ssl.SslBundle
import org.springframework.boot.ssl.SslManagerBundle
import java.security.KeyStore
import java.security.Provider
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.KeyManagerFactorySpi
import javax.net.ssl.ManagerFactoryParameters
import javax.net.ssl.TrustManagerFactory

/**
 * A server certificate whose files are read again every minute, so new connections get the one cert-manager renewed;
 * Spring Boot's gRPC server keeps the bundle it started with. Failed reads keep the last one and are logged by gRPC.
 */
class RenewedCertificate(
    files: GrpcTlsProperties,
    executor: ScheduledExecutorService,
) : AutoCloseable {
    private val keys = AdvancedTlsX509KeyManager()
    private val reading =
        keys.updateIdentityCredentials(
            files.certificate.toFile(),
            files.privateKey.toFile(),
            1,
            TimeUnit.MINUTES,
            executor,
        )

    fun bundle(): SslBundle {
        // The JDK's own authorities, as in any bundle without a trust store; no client shows a certificate here.
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trust.init(null as KeyStore?)
        return SslBundle.of(null, null, null, null, SslManagerBundle.of(FixedKeyManagerFactory(keys), trust))
    }

    override fun close() = reading.close()
}

/** Hands out one key manager, which the JDK offers no factory for. */
private class FixedKeyManagerFactory(
    manager: KeyManager,
) : KeyManagerFactory(
        object : KeyManagerFactorySpi() {
            override fun engineInit(
                keyStore: KeyStore?,
                password: CharArray?,
            ) = Unit

            override fun engineInit(parameters: ManagerFactoryParameters?) = Unit

            override fun engineGetKeyManagers() = arrayOf(manager)
        },
        object : Provider("OgCloud", "1", "A fixed key manager") {},
        "Fixed",
    )
