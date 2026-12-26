package io.ogwars.cloud.controller.runtime

import io.ogwars.cloud.contracts.internal.v1.RuntimeBundle
import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.RuntimeProperties
import io.ogwars.cloud.controller.kube.PodLayout
import io.ogwars.cloud.controller.lifecycle.LifecycleFixture
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.job.Job
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.job.JobState
import io.ogwars.cloud.domain.runtime.Platform
import io.ogwars.cloud.domain.runtime.RuntimeProfiles
import io.ogwars.cloud.domain.store.InMemoryObjectStore
import io.ogwars.cloud.domain.store.JobStore
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.livestate.ValkeyReadModelStore
import io.ogwars.cloud.persistence.JdbcJobStore
import io.ogwars.cloud.persistence.JsonCodec
import io.ogwars.cloud.persistence.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.UUID

class RuntimeBundlesTest {
    private val f = LifecycleFixture(listOf(group(GroupType.PROXY, id = "proxy")))
    private val objects = InMemoryObjectStore()
    private val artifacts = InMemoryRuntimeArtifactStore()
    private val readModels = ValkeyReadModelStore(TestValkey.connection)
    private val jobs = JdbcJobStore(TestDatabase.jdbc, JsonCodec())
    private val pluginsDir = Files.createTempDirectory("ogcloud-plugins")
    private val viaUrl = URI("https://cdn.modrinth.com/data/test/ViaVersion.jar")
    private var withVia = true
    private var viaBytes = "via-1".toByteArray()
    private var viaAlgorithm = Digests.SHA_512
    private var viaHash = digest("SHA-512", viaBytes)
    private val downloads = mutableListOf<URI>()

    // The real catalog pins real jars; these tests plan a Velocity bundle with their own bytes and hashes.
    private val plan =
        BundlePlan { profile ->
            if (profile.platform != Platform.VELOCITY) {
                emptyList()
            } else {
                listOfNotNull(
                    BundleSource.LocalFile("plugins/ogcloud-velocity.jar", pluginsDir.resolve("ogcloud-velocity.jar")),
                    BundleSource.Download("plugins/ViaVersion.jar", viaUrl, viaAlgorithm, viaHash).takeIf { withVia },
                    BundleSource.Generated(
                        "velocity.toml",
                        GeneratedConfigs.velocityToml(onlineMode = true).toByteArray(),
                    ),
                )
            }
        }
    private val bundles =
        RuntimeBundles(
            plan,
            { url ->
                downloads += url
                viaBytes.inputStream()
            },
            objects,
            artifacts,
            readModels,
            f.servers,
            jobs,
            { UUID.randomUUID() },
            RuntimeProperties(pluginsDir = pluginsDir),
            f.clock,
            SimpleMeterRegistry(),
        )

    init {
        TestDatabase.jdbc.sql("delete from jobs").update()
        Files.writeString(pluginsDir.resolve("ogcloud-velocity.jar"), "ogcloud-1")
    }

    @Test
    fun `the first sync stores every file and publishes the manifest`() {
        bundles.runOnce()

        val manifest = RuntimeBundle.parseFrom(readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity"))
        manifest.artifactsList.map { it.path } shouldContainExactly
            listOf("plugins/ViaVersion.jar", "plugins/ogcloud-velocity.jar", "velocity.toml")
        manifest.artifactsList.forEach {
            objects.objects
                .getValue(it.objectKey)
                .size
                .toLong() shouldBe it.sizeBytes
        }
        jobs.findActive() shouldBe emptyList()
    }

    @Test
    fun `an unchanged bundle downloads nothing again`() {
        bundles.runOnce()
        bundles.runOnce()

        downloads.size shouldBe 1
        objects.objects.size shouldBe 3
    }

    // A sync runs every minute; an object only goes missing when the bucket is lost, as before a restore.
    @Test
    fun `stored objects are checked for again only after a while`() {
        bundles.runOnce()
        val checked = objects.heads

        bundles.runOnce()
        objects.heads shouldBe checked
        f.clock.advance(RuntimeProperties().objectCheckInterval)
        bundles.runOnce()
        objects.heads shouldBe checked + 3
    }

    @Test
    fun `objects missing from storage, as after a restore, are stored again without a rollout`() {
        bundles.runOnce()
        f.request(group(GroupType.PROXY, id = "proxy"))
        objects.objects.clear()

        f.clock.advance(RuntimeProperties().objectCheckInterval)
        bundles.runOnce()

        val manifest = RuntimeBundle.parseFrom(readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity"))
        objects.objects.keys shouldContainAll manifest.artifactsList.map { it.objectKey }
        jobs.findActive() shouldBe emptyList()
    }

    @Test
    fun `a changed plugin gets a new object and running proxies get one rollout`() {
        bundles.runOnce()
        f.request(group(GroupType.PROXY, id = "proxy"))
        val before = RuntimeBundle.parseFrom(readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity")).digest

        Files.writeString(pluginsDir.resolve("ogcloud-velocity.jar"), "ogcloud-2")
        bundles.runOnce()
        bundles.runOnce()

        val after = RuntimeBundle.parseFrom(readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity")).digest
        (after == before) shouldBe false
        objects.objects.size shouldBe 4
        jobs.findActive().map { it.kind to it.payload[JobKinds.PROFILE_ID] } shouldContainExactly
            listOf(JobKinds.BUNDLE_ROLLOUT to "velocity")
    }

    @Test
    fun `a bundle that changed while its manifest was lost still rolls out`() {
        bundles.runOnce()
        f.request(group(GroupType.PROXY, id = "proxy"))
        readModels.delete(ReadModelKind.RUNTIME_BUNDLE, "velocity")
        bundles.runOnce()
        jobs.findActive() shouldBe emptyList()

        readModels.delete(ReadModelKind.RUNTIME_BUNDLE, "velocity")
        Files.writeString(pluginsDir.resolve("ogcloud-velocity.jar"), "ogcloud-2")
        bundles.runOnce()

        jobs.findActive().map { it.kind } shouldContainExactly listOf(JobKinds.BUNDLE_ROLLOUT)
    }

    @Test
    fun `a file that left the bundle leaves its records too, so the cleanup deletes it`() {
        bundles.runOnce()
        withVia = false

        bundles.runOnce()

        val left = listOf("plugins/ogcloud-velocity.jar", "velocity.toml")
        artifacts.findByProfile("velocity").map { it.path } shouldContainExactlyInAnyOrder left
        RuntimeBundle
            .parseFrom(readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity"))
            .artifactsList
            .map { it.path } shouldContainExactlyInAnyOrder left
    }

    @Test
    fun `a profile OgCloud no longer has leaves neither records nor a manifest`() {
        bundles.runOnce()
        val old = artifacts.findByProfile("velocity").first().copy(profileId = "velocity-4.3.0")
        artifacts.save(old)
        readModels.put(ReadModelKind.RUNTIME_BUNDLE, "velocity-4.3.0", ByteArray(0))

        bundles.runOnce()

        artifacts.profileIds() shouldBe setOf("velocity")
        readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity-4.3.0") shouldBe null
        (readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity") == null) shouldBe false
    }

    // A running rollout has replaced servers already, and those got the bundle from before the second change.
    @Test
    fun `a bundle that changes again while its rollout runs gets another rollout`() {
        bundles.runOnce()
        f.request(group(GroupType.PROXY, id = "proxy"))
        Files.writeString(pluginsDir.resolve("ogcloud-velocity.jar"), "ogcloud-2")
        bundles.runOnce()
        jobs.update(jobs.findActive().single().copy(state = JobState.RUNNING))

        Files.writeString(pluginsDir.resolve("ogcloud-velocity.jar"), "ogcloud-3")
        bundles.runOnce()

        jobs.findActive().map { it.state } shouldContainExactlyInAnyOrder listOf(JobState.RUNNING, JobState.QUEUED)
    }

    // A network may name a build by a link whose bytes change, such as "latest" (D-0284).
    @Test
    fun `a new hash behind the same link is downloaded again`() {
        viaAlgorithm = Digests.SHA_256
        viaHash = digest("SHA-256", viaBytes)
        bundles.runOnce()

        viaBytes = "via-2".toByteArray()
        viaHash = digest("SHA-256", viaBytes)
        bundles.runOnce()

        RuntimeBundle
            .parseFrom(readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity"))
            .artifactsList
            .single { it.path == "plugins/ViaVersion.jar" }
            .sha256 shouldBe viaHash
    }

    @Test
    fun `a rollout that failed to be queued is queued by the next run`() {
        bundles.runOnce()
        f.request(group(GroupType.PROXY, id = "proxy"))
        Files.writeString(pluginsDir.resolve("ogcloud-velocity.jar"), "ogcloud-2")
        val failingOnce =
            object : JobStore by jobs {
                var failures = 1

                override fun create(job: Job) {
                    if (failures-- > 0) throw IllegalStateException("database unavailable")
                    jobs.create(job)
                }
            }
        val flaky =
            RuntimeBundles(plan, {
                viaBytes.inputStream()
            }, objects, artifacts, readModels, f.servers, failingOnce, {
                UUID.randomUUID()
            }, RuntimeProperties(pluginsDir = pluginsDir), f.clock, SimpleMeterRegistry())

        flaky.runOnce()
        flaky.runOnce()

        jobs.findActive().map { it.kind } shouldContainExactly listOf(JobKinds.BUNDLE_ROLLOUT)
    }

    @Test
    fun `a download that does not match the pinned hash is not stored`() {
        viaHash = "0".repeat(128)

        bundles.runOnce()

        objects.objects.keys.none { it.endsWith("ViaVersion.jar") } shouldBe true
        readModels.get(ReadModelKind.RUNTIME_BUNDLE, "velocity") shouldBe null
    }

    @Test
    fun `the generated Velocity config forwards with BungeeGuard behind the PROXY protocol`() {
        val toml = GeneratedConfigs.velocityToml(onlineMode = true)

        toml shouldContain "player-info-forwarding-mode = \"bungeeguard\""
        toml shouldContain "haproxy-protocol = true"
        toml shouldContain "login-ratelimit = 0"
        // On by default, it lets any backend kick and move anyone (D-0294).
        toml shouldContain "bungee-plugin-message-channel = false"
        toml shouldContain "forwarding-secret-file = \"${PodLayout.FORWARDING_SECRET_FILE}\""
        GeneratedConfigs.viaVersionConfig() shouldContain "block-protocols: [\"<47\"]"
    }

    @Test
    fun `ViaVersion caches neither every block nor the light a player on a 1_8 server sees`() {
        GeneratedConfigs.viaVersionConfig().lines() shouldContainAll
            listOf("reduce-blockstorage-memory: true", "cache-1_17-light: false")
    }

    @Test
    fun `bundles are synced every minute`() {
        // Pods wait for their bundle, and on a fresh cluster the first sync may run before object storage is ready.
        RuntimeProperties().syncInterval shouldBe Duration.ofMinutes(1)
    }

    @Test
    fun `proxies authenticate players with Mojang unless a private cluster turns it off`() {
        GeneratedConfigs.velocityToml(onlineMode = true) shouldContain
            "online-mode = true\nforce-key-authentication = true\n"
        GeneratedConfigs.velocityToml(onlineMode = false) shouldContain
            "online-mode = false\nforce-key-authentication = false\n"
    }

    @Test
    fun `the Velocity bundle carries the configured online mode`() {
        val toml =
            CatalogBundlePlan(RuntimeProperties(proxyOnlineMode = false), BedrockProperties())
                .sourcesFor(RuntimeProfiles.ALL.first { it.platform == Platform.VELOCITY })
                .filterIsInstance<BundleSource.Generated>()
                .single { it.path == "velocity.toml" }
                .content
                .decodeToString()

        toml shouldContain "online-mode = false"
    }

    @Test
    fun `a platform's bundle holds its integration's jar in its bundle directory`() {
        CatalogBundlePlan(RuntimeProperties(), BedrockProperties())
            .sourcesFor(RuntimeProfiles.ALL.first { it.platform == Platform.FOLIA })
            .map { it.path } shouldContainExactlyInAnyOrder
            listOf("plugins/ogcloud-paper.jar", "plugins/packetevents.jar")
    }

    @Test
    fun `only proxies carry Floodgate, and only while Bedrock is on`() {
        val on = CatalogBundlePlan(RuntimeProperties(), BedrockProperties(enabled = true))
        val off = CatalogBundlePlan(RuntimeProperties(), BedrockProperties())
        val withFloodgate =
            { plan: BundlePlan ->
                RuntimeProfiles.ALL
                    .filter { profile -> plan.sourcesFor(profile).any { "floodgate" in it.path } }
                    .map { it.platform }
            }

        withFloodgate(on) shouldBe listOf(Platform.VELOCITY)
        withFloodgate(off) shouldBe emptyList()
    }

    @Test
    fun `Floodgate comes from the catalog unless the network names a build of its own`() {
        val own = BedrockProperties.Build(URI("https://example.com/floodgate.jar"), "a".repeat(64))

        floodgateJar(BedrockProperties(enabled = true)) shouldBe
            BundleSource.Download(
                "plugins/floodgate.jar",
                URI(RuntimeProfiles.FLOODGATE_URL),
                Digests.SHA_256,
                RuntimeProfiles.FLOODGATE_SHA256,
            )
        floodgateJar(BedrockProperties(enabled = true, floodgate = own)) shouldBe
            BundleSource.Download("plugins/floodgate.jar", own.url, Digests.SHA_256, own.sha256)
    }

    @Test
    fun `Floodgate reads the mounted key and links no accounts`() {
        val config = GeneratedConfigs.floodgateConfig()

        config shouldContain "key-file-name: \"/var/run/secrets/ogcloud/floodgate/key.pem\""
        config shouldContain "username-prefix: \".\""
        config shouldContain "enable-global-linking: false"
    }

    @Test
    fun `a Floodgate build needs https and a whole hash`() {
        shouldThrow<IllegalArgumentException> {
            BedrockProperties.Build(URI("http://example.com/floodgate.jar"), "a".repeat(64))
        }
        shouldThrow<IllegalArgumentException> {
            BedrockProperties.Build(URI("https://example.com/floodgate.jar"), "abc")
        }
    }

    private fun floodgateJar(bedrock: BedrockProperties) =
        CatalogBundlePlan(RuntimeProperties(), bedrock)
            .sourcesFor(RuntimeProfiles.ALL.first { it.platform == Platform.VELOCITY })
            .single { it.path == "plugins/floodgate.jar" }

    private fun digest(
        algorithm: String,
        bytes: ByteArray,
    ) = HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes))
}
