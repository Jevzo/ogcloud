package io.ogwars.cloud.controller.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

/** Bedrock players, who reach the proxies through Geyser pods and Floodgate (D-0286). */
@ConfigurationProperties("ogcloud.controller.bedrock")
data class BedrockProperties(
    val enabled: Boolean = false,
    /** Secret in the game namespace holding the key Geyser and the proxies' Floodgate share. */
    val floodgateSecret: String = "ogcloud-floodgate",
    /** A Floodgate build in place of the catalog's, named with its hash (D-0284). */
    val floodgate: Build? = null,
) {
    data class Build(
        val url: URI,
        val sha256: String,
    ) {
        init {
            require(url.scheme == "https") { "The Floodgate build's url must be https, got $url" }
            require(SHA_256.matches(sha256)) { "The Floodgate build's sha256 must be 64 lowercase hex characters" }
        }
    }

    private companion object {
        val SHA_256 = Regex("[0-9a-f]{64}")
    }
}
