package io.ogwars.cloud.controller.grpc

import io.ogwars.cloud.controller.config.GrpcTlsProperties
import org.springframework.boot.autoconfigure.ssl.SslBundleRegistrar
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

@Configuration(proxyBeanMethods = false)
class GrpcTlsConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    fun certificateReader(): ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor(
            Thread
                .ofPlatform()
                .daemon()
                .name("grpc-certificate")
                .factory(),
        )

    @Bean
    fun renewedCertificate(
        files: GrpcTlsProperties,
        certificateReader: ScheduledExecutorService,
    ) = RenewedCertificate(files, certificateReader)

    /** The bundle that `spring.grpc.server.ssl.bundle` names. */
    @Bean
    fun grpcBundle(certificate: RenewedCertificate) =
        SslBundleRegistrar { it.registerBundle(BUNDLE, certificate.bundle()) }

    private companion object {
        const val BUNDLE = "grpc"
    }
}
