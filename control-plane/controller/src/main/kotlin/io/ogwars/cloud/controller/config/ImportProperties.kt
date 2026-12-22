package io.ogwars.cloud.controller.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize
import java.net.URI
import java.time.Duration

/** Limits and sources of modpack imports (D-0263, D-0266). */
@ConfigurationProperties("ogcloud.controller.imports")
data class ImportProperties(
    /** The largest template a pack may unpack to; the pack and the template lie on the controller's disk meanwhile. */
    val maxSize: DataSize = DataSize.ofGigabytes(DEFAULT_MAX_GIGABYTES),
    val maxFiles: Int = 20_000,
    /** An import that takes longer is stopped and tried again, so a download that hangs cannot block others. */
    val attemptTimeout: Duration = Duration.ofHours(1),
    /** Where a pack's files may come from: the hosts the .mrpack format names. */
    val allowedOrigins: Set<URI> =
        setOf(
            URI("https://cdn.modrinth.com"),
            URI("https://github.com"),
            URI("https://raw.githubusercontent.com"),
            URI("https://gitlab.com"),
        ),
    val modrinthApi: URI = URI("https://api.modrinth.com"),
) {
    private companion object {
        const val DEFAULT_MAX_GIGABYTES = 8L
    }
}
