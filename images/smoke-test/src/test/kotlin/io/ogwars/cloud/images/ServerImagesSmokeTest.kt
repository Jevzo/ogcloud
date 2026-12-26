package io.ogwars.cloud.images

import io.ogwars.cloud.contracts.PodEnv
import io.ogwars.cloud.contracts.SaveHold
import io.ogwars.cloud.controller.kube.PodLayout
import io.ogwars.cloud.controller.runtime.GeneratedConfigs
import io.ogwars.cloud.domain.runtime.Platform
import io.ogwars.cloud.domain.runtime.ProfileRole
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.runtime.RuntimeProfiles
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import java.nio.file.Path
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Every server image boots with OgCloud's plugin and the bundle plugins it depends on (D-0139). Nothing answers at
 * the gateway address, so the plugin enables and keeps reconnecting, as in a pod whose gateway is down.
 */
class ServerImagesSmokeTest {
    @ParameterizedTest
    @MethodSource("profiles")
    fun `the server boots with OgCloud enabled`(profile: RuntimeProfile) {
        val checks = ImageChecks.of(profile.platform)
        GenericContainer(DockerImageName.parse(imageOf(profile))).use { server ->
            seed(server, profile)
            server
                .withEnv(environment(profile))
                // The template loader fills /data in a pod; here the seed is copied as the image's user.
                .withCreateContainerCmdModifier {
                    it.withEntrypoint(
                        "sh",
                        "-c",
                        "cp -R $SEED/. /data && exec $ENTRYPOINT",
                    )
                }.withExposedPorts(MINECRAFT_PORT)
                .waitingFor(Wait.forLogMessage(DONE, 1).withStartupTimeout(STARTUP))
                .start()

            val logs = server.logs
            logs shouldContain checks.enabled
            checks.failures.forEach { logs shouldNotContain it }
            // Without it glibc keeps the network buffers Netty frees, until the server outgrows its limit (D-0282).
            server.execInContainer("cat", "/proc/1/environ").stdout shouldContain "MALLOC_MMAP_THRESHOLD_=131072"
            if (profile.platform == Platform.VELOCITY) {
                // The proxy forwards with the newest token (D-0065).
                server.execInContainer("cat", PodLayout.FORWARDING_SECRET_FILE).stdout shouldBe FORWARDING_TOKEN
                // Velocity rewrites a config of an older format without a word; it is time to follow it then.
                server.execInContainer("cat", "/data/$VELOCITY_CONFIG").stdout shouldBe velocityToml
            } else {
                refusesForgedLogins(server, profile)
                answersTheTemplateAgent(server, profile)
            }
        }
    }

    /**
     * Only a login with OgCloud's token gets in (D-0065). The server itself would take any forwarded one, so without
     * OgCloud's check anybody who reaches its port could be anybody.
     */
    private fun refusesForgedLogins(
        server: GenericContainer<*>,
        profile: RuntimeProfile,
    ) {
        val port = server.getMappedPort(MINECRAFT_PORT)
        // Fabric API ends every connection without a word until the server has started, a moment after it says "Done".
        val forged =
            runBlocking {
                eventually(STARTED) { ForwardedLogin("stolen-token").answer(server.host, port, profile.protocol) }
            }
        val forwarded = ForwardedLogin(FORWARDING_TOKEN).answer(server.host, port, profile.protocol)

        forged.shouldBeInstanceOf<LoginAnswer.Refused>()
        server.logs shouldContain "unknown forwarding token"
        forwarded shouldBe LoginAnswer.Taken
    }

    /**
     * The template agent's request (D-0323): the server writes its world and answers. Stopped before the request is gone, it
     * still writes its world a last time. That nothing is written in between is not looked at here.
     */
    private fun answersTheTemplateAgent(
        server: GenericContainer<*>,
        profile: RuntimeProfile,
    ) {
        val request = "/data/${SaveHold.REQUEST_FILE}"
        // The template loader made the directory in a pod.
        val ask = "mkdir -p $(dirname $request) && echo 'smoke ${SaveHold.WRITE_FIRST}' > $request"
        server.execInContainer("sh", "-c", ask).exitCode shouldBe 0
        val asked = written(server, SaveHold.REQUEST_FILE)
        runBlocking {
            eventually(SaveHold.ANSWER_SECONDS.seconds) {
                server.execInContainer("cat", "/data/${SaveHold.ANSWER_FILE}").stdout.trim() shouldBe "smoke"
            }
        }
        // Each region of Folia saves only its own chunks, so there the files are what it saved last.
        if (profile.platform != Platform.FOLIA) written(server, LEVEL) shouldBeGreaterThanOrEqual asked
        server.logs shouldNotContain "could not be written before they are read"
        val answered = written(server, SaveHold.ANSWER_FILE)

        server.dockerClient
            .stopContainerCmd(server.containerId)
            .withTimeout(STOP_SECONDS)
            .exec()

        written(server, LEVEL) shouldBeGreaterThanOrEqual answered
        // Minecraft's word for a world that is written after it was closed.
        server.logs shouldNotContain "is already closed"
    }

    /** When a file below /data was last written; also of a container that has stopped. */
    private fun written(
        server: GenericContainer<*>,
        file: String,
    ): Long =
        TarArchiveInputStream(
            server.dockerClient.copyArchiveFromContainerCmd(server.containerId, "/data/$file").exec(),
        ).use { it.nextEntry.lastModifiedTime.toMillis() }

    /** What a server needs besides its heap hardly depends on its limit, so small ones must not give the heap most. */
    @ParameterizedTest
    @CsvSource(
        "paper-26.3, 768, '', 384",
        "paper-26.3, 1536, '', 836",
        "paper-26.3, 2048, '', 1348",
        "paper-26.3, 4096, '', 3072",
        "paper-26.3, 1536, -Xmx512m, 512",
        "paper-26.3, 1536, -XX:MaxRAMPercentage=80, 1229",
        "velocity, 1024, '', 512",
    )
    fun `the heap leaves room for the rest of the server`(
        profileId: String,
        limitMb: Long,
        groupFlags: String,
        heapMb: Long,
    ) {
        val profile = requireNotNull(RuntimeProfile.find(profileId))
        GenericContainer(DockerImageName.parse(imageOf(profile))).use { server ->
            server
                .withEnv(PodEnv.JVM_FLAGS, "$groupFlags -XX:+PrintFlagsFinal -version".trim())
                .withCreateContainerCmdModifier { it.hostConfig?.withMemory(limitMb * MEBIBYTE) }
                .withStartupCheckStrategy(OneShotStartupCheckStrategy().withTimeout(STARTUP))
                .start()

            val bytes =
                MAX_HEAP
                    .find(server.logs)
                    ?.groupValues
                    ?.get(1)
                    ?.toLong()
            // G1 rounds the heap up to whole regions.
            requireNotNull(bytes) / MEBIBYTE shouldBeInRange heapMb - 1..heapMb + LARGEST_REGION_MB
        }
    }

    private fun seed(
        server: GenericContainer<*>,
        profile: RuntimeProfile,
    ) {
        // The jar the controller would put into the bundle (D-0079), as `mise run images:build` staged it.
        val bundle = "$SEED/${profile.platform.bundleDirectory}"
        val plugin = Path.of(property("artifacts"), "plugins", "ogcloud-${profile.platform.integration}.jar")
        server.withCopyFileToContainer(MountableFile.forHostPath(plugin), "$bundle/ogcloud.jar")
        RuntimeProfiles.PLUGINS
            .filter { profile.platform in it.platforms && it.id in BUNDLE_DEPENDENCIES }
            .forEach {
                server.withCopyFileToContainer(
                    MountableFile.forHostPath(BundlePlugins.download(it)),
                    "$bundle/${it.file}",
                )
            }
        if (profile.role == ProfileRole.BACKEND) {
            server
                .withCopyToContainer(Transferable.of("eula=true\n"), "$SEED/eula.txt")
                // As the template loader's overlays set them (D-0119): the proxies decide who joins.
                .withCopyToContainer(
                    Transferable.of("online-mode=false\nwhite-list=false\n"),
                    "$SEED/server.properties",
                ).withCopyToContainer(Transferable.of("settings:\n  bungeecord: true\n"), "$SEED/spigot.yml")
        } else {
            server.withCopyToContainer(Transferable.of(velocityToml), "$SEED/$VELOCITY_CONFIG")
        }
        server
            .withCopyFileToContainer(MountableFile.forClasspathResource("smoke-ca.crt"), "$SECRETS/ca.crt")
            .withCopyToContainer(Transferable.of("smoke-token\n"), "$SECRETS/token")
            .withCopyToContainer(Transferable.of("old-forwarding\n$FORWARDING_TOKEN\n\n"), "$SECRETS/forwarding")
    }

    private fun environment(profile: RuntimeProfile) =
        mapOf(
            PodEnv.SERVER_ID to "0192d2c10000700080000000000000aa",
            PodEnv.GROUP_ID to "smoke",
            PodEnv.GROUP_TYPE to if (profile.platform == Platform.VELOCITY) "PROXY" else "DYNAMIC",
            PodEnv.MAX_PLAYERS to "20",
            PodEnv.GATEWAY_ADDRESS to "gateway.invalid:8443",
            PodEnv.GATEWAY_TOKEN_FILE to "$SECRETS/token",
            PodEnv.GATEWAY_CA_FILE to "$SECRETS/ca.crt",
            PodEnv.FORWARDING_TOKENS_FILE to "$SECRETS/forwarding",
            PodEnv.PROFILE_ID to profile.id,
        ) +
            if (profile.platform ==
                Platform.VELOCITY
            ) {
                mapOf(PodEnv.FORWARDING_SECRET_FILE to PodLayout.FORWARDING_SECRET_FILE)
            } else {
                emptyMap()
            }

    private fun imageOf(profile: RuntimeProfile) =
        "${property("registry")}/${profile.platform.name.lowercase()}:${profile.version}-${property("version")}"

    companion object {
        private const val SEED = "/seed"
        private const val SECRETS = "/seed-secrets"
        private const val FORWARDING_TOKEN = "smoke-forwarding"
        private const val MINECRAFT_PORT = 25565
        private const val ENTRYPOINT = "/opt/ogcloud/start.sh"

        private const val VELOCITY_CONFIG = "velocity.toml"
        private val velocityToml = GeneratedConfigs.velocityToml(onlineMode = true)
        private const val LEVEL = "world/level.dat"
        private const val STOP_SECONDS = 60
        private const val DONE = ".*Done \\(.*"
        private const val MEBIBYTE = 1024L * 1024
        private const val LARGEST_REGION_MB = 8L
        private val MAX_HEAP = Regex("""MaxHeapSize\s+=\s+(\d+)""")
        private val STARTUP = Duration.ofMinutes(3)
        private val STARTED = 30.seconds

        /** Bundle jars OgCloud's plugins and mods cannot start without; the Via plugins are optional on the proxy. */
        private val BUNDLE_DEPENDENCIES = setOf("packetevents", "fabric-api", "fabric-permissions-api")

        @JvmStatic
        fun profiles() = RuntimeProfiles.ALL.map { Named.of(it.id, it) }
    }
}

/** The smoke settings Gradle passes, set by `mise run check:images`. */
internal fun property(name: String): String =
    checkNotNull(
        System.getProperty("ogcloud.smoke.$name"),
    ) { "ogcloud.smoke.$name is not set; run mise run check:images" }

/** What a platform logs when OgCloud's plugin enabled, and what it logs when it did not. */
private data class ImageChecks(
    val enabled: String,
    val failures: List<String>,
) {
    companion object {
        private val bukkit =
            ImageChecks("[OgCloud] Enabling OgCloud", listOf("Error occurred while enabling OgCloud", "Could not load"))

        fun of(platform: Platform) =
            when (platform.integration) {
                "paper", "pandaspigot" -> {
                    bukkit
                }

                "velocity" -> {
                    ImageChecks(
                        "Loaded plugin ogcloud",
                        listOf("Couldn't pass ProxyInitializeEvent to ogcloud"),
                    )
                }

                // The mixins apply as the server's classes load; one that fails stops the server before "Done".
                "fabric", "neoforge" -> {
                    ImageChecks(
                        "OgCloud is running",
                        listOf("OgCloud could not start", "Mixin apply", "Incompatible mods", "Mod loading has failed"),
                    )
                }

                else -> {
                    throw IllegalArgumentException("No smoke checks for $platform yet")
                }
            }
    }
}
