package io.ogwars.cloud.controller.runtime

import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.RuntimeProperties
import io.ogwars.cloud.domain.runtime.Platform
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.runtime.RuntimeProfiles
import org.springframework.stereotype.Component
import java.net.URI
import java.nio.file.Path

/** Where one file of a runtime bundle comes from; [path] is relative to the server directory. */
sealed interface BundleSource {
    val path: String

    /** A third-party jar, checked against its pinned [hash] of the given [algorithm] ([Digests]). */
    data class Download(
        override val path: String,
        val url: URI,
        val algorithm: String,
        val hash: String,
    ) : BundleSource

    /** OgCloud's own plugin from the controller image. */
    data class LocalFile(
        override val path: String,
        val file: Path,
    ) : BundleSource

    class Generated(
        override val path: String,
        val content: ByteArray,
    ) : BundleSource
}

/** Which files a profile's bundle holds (D-0079). */
fun interface BundlePlan {
    fun sourcesFor(profile: RuntimeProfile): List<BundleSource>
}

@Component
class CatalogBundlePlan(
    private val properties: RuntimeProperties,
    private val bedrock: BedrockProperties,
) : BundlePlan {
    override fun sourcesFor(profile: RuntimeProfile): List<BundleSource> {
        val ownJar = "ogcloud-${profile.platform.integration}.jar"
        val directory = profile.platform.bundleDirectory
        val sources =
            listOf(BundleSource.LocalFile("$directory/$ownJar", properties.pluginsDir.resolve(ownJar))) +
                profile.plugins.map {
                    BundleSource.Download("$directory/${it.file}", URI(it.url), Digests.SHA_512, it.sha512)
                }
        return if (profile.platform == Platform.VELOCITY) {
            sources +
                listOf(
                    BundleSource.Generated(
                        VELOCITY_CONFIG,
                        GeneratedConfigs.velocityToml(properties.proxyOnlineMode).toByteArray(),
                    ),
                    BundleSource.Generated(VIAVERSION_CONFIG, GeneratedConfigs.viaVersionConfig().toByteArray()),
                ) + floodgate()
        } else {
            sources
        }
    }

    private fun floodgate(): List<BundleSource> {
        if (!bedrock.enabled) return emptyList()
        val url = bedrock.floodgate?.url ?: URI(RuntimeProfiles.FLOODGATE_URL)
        val sha256 = bedrock.floodgate?.sha256 ?: RuntimeProfiles.FLOODGATE_SHA256
        return listOf(
            BundleSource.Download(FLOODGATE_JAR, url, Digests.SHA_256, sha256),
            BundleSource.Generated(FLOODGATE_CONFIG, GeneratedConfigs.floodgateConfig().toByteArray()),
        )
    }

    private companion object {
        const val VELOCITY_CONFIG = "velocity.toml"
        const val VIAVERSION_CONFIG = "plugins/viaversion/config.yml"
        const val FLOODGATE_JAR = "plugins/floodgate.jar"
        const val FLOODGATE_CONFIG = "plugins/floodgate/config.yml"
    }
}
