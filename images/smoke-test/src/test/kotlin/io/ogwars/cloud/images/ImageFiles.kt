package io.ogwars.cloud.images

import io.ogwars.cloud.domain.runtime.RuntimeProfile
import com.github.dockerjava.api.DockerClient
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.testcontainers.DockerClientFactory

/** A platform image, tagged by OgCloud's version alone. */
internal fun imageOf(name: String) = "${property("registry")}/$name:${property("version")}"

internal fun imageOf(profile: RuntimeProfile) =
    "${property("registry")}/${profile.platform.name.lowercase()}:${profile.version}-${property("version")}"

/** The smoke settings Gradle passes, set by `mise run check:images`. */
internal fun property(name: String): String =
    checkNotNull(
        System.getProperty("ogcloud.smoke.$name"),
    ) { "ogcloud.smoke.$name is not set; run mise run check:images" }

/** What lies in [image], read from a container that never starts, as most images have no shell. */
internal class ImageFiles(
    private val image: String,
) {
    private val docker: DockerClient = DockerClientFactory.instance().client()

    /** The names of the files below [path]. */
    fun below(path: String): List<String> =
        read(path) { tar ->
            generateSequence { tar.nextEntry }
                .filterNot { it.isDirectory }
                .map {
                    it.name.substringAfterLast(
                        '/',
                    )
                }.toList()
        }

    fun text(path: String): String =
        read(path) { tar ->
            checkNotNull(tar.nextEntry) { "$image has no $path" }
            tar.readAllBytes().decodeToString()
        }

    private fun <T> read(
        path: String,
        reading: (TarArchiveInputStream) -> T,
    ): T {
        val id = docker.createContainerCmd(image).exec().id
        try {
            return TarArchiveInputStream(docker.copyArchiveFromContainerCmd(id, path).exec()).use(reading)
        } finally {
            docker.removeContainerCmd(id).withForce(true).exec()
        }
    }
}
