package io.ogwars.cloud.images

import io.ogwars.cloud.domain.runtime.Platform
import io.ogwars.cloud.domain.runtime.RuntimeProfiles
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/** Every image names the software of others in it, with its licences, beside OgCloud's own (D-0360). */
class ThirdPartyTest {
    @ParameterizedTest
    @MethodSource("images")
    fun `an image carries OgCloud's licence and the list of what it holds of others`(image: String) {
        val files = ImageFiles(image)

        files.text("/licenses/LICENSE") shouldContain "OgCloud License"
        listed(files).shouldNotBeEmpty()
    }

    @ParameterizedTest
    @ValueSource(strings = ["api", "controller"])
    fun `every library of a Spring service stands in its list`(service: String) {
        val files = ImageFiles(imageOf(service))

        // OgCloud's own modules carry no version.
        missing(files, files.below("/app/BOOT-INF/lib").filter { VERSIONED in it }).shouldBeEmpty()
    }

    @ParameterizedTest
    @MethodSource("serversWithLibraries")
    fun `every library of a server stands in its list`(image: String) {
        val files = ImageFiles(image)

        missing(files, files.below("/opt/ogcloud/server/libraries").filter { it.endsWith(".jar") }).shouldBeEmpty()
    }

    @ParameterizedTest
    @MethodSource("serversOfOneJar")
    fun `a server of one jar names the libraries unpacked into it`(image: String) {
        ImageFiles(image)
            .text("/licenses/THIRD-PARTY.txt")
            .lines()
            .filter { " inside " in it }
            .shouldNotBeEmpty()
    }

    /** The [jars] that no line of the image's list names. */
    private fun missing(
        files: ImageFiles,
        jars: List<String>,
    ): List<String> {
        jars.shouldNotBeEmpty()
        val known = listed(files)
        return jars.filter { jar -> known.none { jar.startsWith(it, ignoreCase = true) } }
    }

    /** Every "group:library version" of the list as the start of a jar's name. */
    private fun listed(files: ImageFiles): List<String> =
        files
            .text("/licenses/THIRD-PARTY.txt")
            .lineSequence()
            .windowed(2)
            .filter { (_, next) -> next.startsWith("  Licence: ") }
            // Guava's metadata calls its version Android's, also where the jar is the other one.
            .map { (component) -> component.substringAfter(':').replace(' ', '-').removeSuffix("-android") }
            .toList()

    private companion object {
        val VERSIONED = Regex("""-\d""")
        val PLATFORM =
            listOf(
                "api",
                "controller",
                "gateway",
                "loadbalancer",
                "template-loader",
                "bootstrap",
                "backup",
                "web",
                "geyser",
            )

        @JvmStatic
        fun images() = PLATFORM.map(::imageOf) + RuntimeProfiles.ALL.map(::imageOf)

        val ONE_JAR = setOf(Platform.VELOCITY, Platform.PANDASPIGOT)

        @JvmStatic
        fun serversWithLibraries() = RuntimeProfiles.ALL.filter { it.platform !in ONE_JAR }.map(::imageOf)

        @JvmStatic
        fun serversOfOneJar() = RuntimeProfiles.ALL.filter { it.platform in ONE_JAR }.map(::imageOf) + imageOf("geyser")
    }
}
