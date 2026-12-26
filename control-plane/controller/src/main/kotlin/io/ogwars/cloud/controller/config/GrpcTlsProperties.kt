package io.ogwars.cloud.controller.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.nio.file.Path

/** The PEM files of the internal gRPC server's certificate, which cert-manager renews (D-0041). */
@ConfigurationProperties("ogcloud.controller.grpc-tls")
data class GrpcTlsProperties(
    val certificate: Path,
    val privateKey: Path,
)
