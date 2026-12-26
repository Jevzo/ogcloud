package io.ogwars.cloud.controller.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.nio.file.Path
import java.time.Duration

@ConfigurationProperties("ogcloud.controller.runtime")
data class RuntimeProperties(
    /** OgCloud's own plugin and mod jars, one `ogcloud-<integration>.jar` each, shipped in the controller image (D-0079). */
    val pluginsDir: Path = Path.of("/opt/ogcloud/plugins"),
    /** Short, since pods wait for their bundle and a sync that finds everything current downloads nothing. */
    val syncInterval: Duration = Duration.ofMinutes(1),
    /** How long a stored object counts as there before a sync checks it again; a restarted controller checks at once. */
    val objectCheckInterval: Duration = Duration.ofHours(1),
    /** For the server to answer. */
    val downloadTimeout: Duration = Duration.ofMinutes(2),
    /** For the whole file, so a connection that goes silent halfway cannot hold up every other bundle. */
    val transferTimeout: Duration = Duration.ofMinutes(15),
    /** Whether proxies authenticate players with Mojang; only private test clusters turn it off (D-0162). */
    val proxyOnlineMode: Boolean = true,
)
