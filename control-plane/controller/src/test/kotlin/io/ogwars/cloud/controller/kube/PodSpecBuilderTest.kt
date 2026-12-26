package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.contracts.PodEnv
import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.ImageOverride
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.server
import io.ogwars.cloud.service.GoldenFiles
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.client.utils.Serialization
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.Duration

class PodSpecBuilderTest {
    private val builder = PodSpecBuilder(HETZNER, BedrockProperties())
    private val lobby = GroupId("lobby")

    @Test
    fun `a dynamic Paper server on the game pool`() {
        GoldenFiles.assertMatches(snapshot("pod-dynamic-paper"), yaml(build(GroupType.DYNAMIC, "bedwars")))
    }

    @Test
    fun `a default-group PandaSpigot lobby`() {
        GoldenFiles.assertMatches(
            snapshot("pod-default-pandaspigot"),
            yaml(build(GroupType.DYNAMIC, "lobby", profile = "pandaspigot-1.8.8")),
        )
    }

    @Test
    fun `a Velocity proxy`() {
        GoldenFiles.assertMatches(snapshot("pod-proxy-velocity"), yaml(build(GroupType.PROXY, "proxy")))
    }

    @Test
    fun `a STATIC server with its volume claim`() {
        GoldenFiles.assertMatches(snapshot("pod-static-paper"), yaml(build(GroupType.STATIC, "smp")))
        GoldenFiles.assertMatches(
            snapshot("pvc-static"),
            yaml(builder.staticVolumeClaim(group(GroupType.STATIC, id = "smp"))),
        )
    }

    @Test
    fun `background saves can be turned off, and only STATIC servers get them and more time to stop (D-0323)`() {
        fun saveInterval(pod: Pod) =
            pod.spec.initContainers
                .single { it.name == PodLayout.AGENT_CONTAINER }
                .env
                .find { it.name == PodEnv.SAVE_INTERVAL }
                ?.value

        val never = PodSpecBuilder(HETZNER.copy(staticSaveInterval = Duration.ZERO), BedrockProperties())

        saveInterval(build(GroupType.STATIC, "smp")) shouldBe "1800s"
        saveInterval(build(GroupType.STATIC, "smp", with = never)) shouldBe null
        saveInterval(build(GroupType.DYNAMIC, "bedwars")) shouldBe null
        GroupType.entries.associateWith { build(it, "g").spec.terminationGracePeriodSeconds } shouldBe
            mapOf(GroupType.PROXY to 90L, GroupType.DYNAMIC to 90L, GroupType.STATIC to 600L)
    }

    @Test
    fun `every container learns the real group type (v1 bug 3)`() {
        GroupType.entries.forEach { type ->
            val spec = build(type, "g-${type.name.lowercase()}").spec

            (spec.containers + spec.initContainers).forEach { container ->
                container.env.single { it.name == PodEnv.GROUP_TYPE }.value shouldBe type.name
            }
        }
    }

    @Test
    fun `pods carry no infrastructure credentials`() {
        GroupType.entries.forEach { type ->
            val spec = build(type, "g-${type.name.lowercase()}").spec
            val containers = spec.containers + spec.initContainers

            spec.automountServiceAccountToken shouldBe false
            containers.flatMap { it.env }.filter { it.valueFrom != null }.shouldBeEmpty()
            containers.flatMap { it.envFrom }.shouldBeEmpty()
            spec.volumes.mapNotNull { it.secret?.secretName } shouldContainExactly listOf(HETZNER.forwardingSecret)
            val projected = spec.volumes.flatMap { it.projected?.sources.orEmpty() }
            projected.mapNotNull { it.serviceAccountToken?.audience } shouldContainExactly
                listOf(HETZNER.gatewayAudience)
            // Besides the token, only the public CA certificate is projected.
            projected.mapNotNull { it.configMap?.name } shouldContainExactly listOf(HETZNER.gatewayCaConfigMap)
        }
    }

    @Test
    fun `only proxies mount Floodgate's key, and only while Bedrock is on`() {
        val bedrock = BedrockProperties(enabled = true)
        val withBedrock = PodSpecBuilder(HETZNER, bedrock)

        fun mountsOf(
            type: GroupType,
            with: PodSpecBuilder,
        ): List<String> {
            val spec = build(type, "g-${type.name.lowercase()}", with).spec
            val volumes = spec.volumes.filter { it.secret?.secretName == bedrock.floodgateSecret }.map { it.name }
            return (spec.containers + spec.initContainers).flatMap { container ->
                container.volumeMounts.filter { it.name in volumes }.map { "${container.name}:${it.mountPath}" }
            }
        }

        mountsOf(GroupType.PROXY, withBedrock) shouldContainExactly listOf("server:/var/run/secrets/ogcloud/floodgate")
        mountsOf(GroupType.DYNAMIC, withBedrock).shouldBeEmpty()
        mountsOf(GroupType.STATIC, withBedrock).shouldBeEmpty()
        mountsOf(GroupType.PROXY, builder).shouldBeEmpty()
    }

    @Test
    fun `the group type label is the group's real type`() {
        build(GroupType.STATIC, "smp").metadata.labels[PodLabels.GROUP_TYPE] shouldBe "static"
    }

    @Test
    fun `minikube pods have no game-pool scheduling`() {
        val spec =
            PodSpecBuilder(HETZNER.copy(gamePool = null), BedrockProperties())
                .let {
                    build(GroupType.DYNAMIC, "bedwars", it)
                }.spec

        spec.tolerations.shouldBeEmpty()
        spec.affinity shouldBe null
    }

    @Test
    fun `image overrides must match an allowed prefix`() {
        val allowed =
            group(
                id = "custom",
            ).copy(imageOverride = ImageOverride("registry.example.com/paper:custom", "pull"))
        val denied = allowed.copy(imageOverride = ImageOverride("docker.io/evil/paper:latest", null))
        val profile = profile("paper-26.3")
        val withAllowList =
            PodSpecBuilder(HETZNER.copy(allowedImagePrefixes = listOf("registry.example.com/")), BedrockProperties())

        withAllowList.image(allowed, profile) shouldBe "registry.example.com/paper:custom"
        shouldThrow<IllegalArgumentException> { withAllowList.image(denied, profile) }
        shouldThrow<IllegalArgumentException> { builder.image(allowed, profile) }
        // It would admit registry.example.com.evil.example too.
        shouldThrow<IllegalArgumentException> {
            HETZNER.copy(allowedImagePrefixes = listOf("registry.example.com"))
        }
    }

    @Test
    fun `an own image is pulled with its group's secret, if the operator allows it (D-0327)`() {
        val image = "registry.example.com/paper:custom"
        val settings =
            HETZNER.copy(
                allowedImagePrefixes = listOf("registry.example.com/paper:"),
                allowedPullSecrets = setOf("registry-login"),
            )
        val builder = PodSpecBuilder(settings, BedrockProperties())

        fun pullSecrets(name: String?): List<String> {
            val group = group(id = "custom").copy(imageOverride = ImageOverride(image, name))
            val server = server(group = "custom", profileId = group.profileId)
            return builder
                .pod(server, group, profile(group.profileId), lobby)
                .spec.imagePullSecrets
                .map { it.name }
        }

        pullSecrets("registry-login") shouldBe listOf("registry-login")
        pullSecrets(null).shouldBeEmpty()
        shouldThrow<IllegalArgumentException> { pullSecrets("ogcloud-forwarding") }
    }

    @Test
    fun `a server is never built into another group's pod`() {
        shouldThrow<IllegalArgumentException> {
            builder.pod(server(group = "bedwars"), group(id = "skywars"), profile("paper-26.3"), lobby)
        }
    }

    private fun build(
        type: GroupType,
        groupId: String,
        with: PodSpecBuilder = builder,
        profile: String? = null,
    ): Pod {
        val group = group(type, id = groupId).let { if (profile != null) it.copy(profileId = profile) else it }
        val server =
            server(state = ServerState.REQUESTED, groupType = type, group = groupId, profileId = group.profileId)
        return with.pod(server, group, profile(group.profileId), lobby)
    }

    private fun profile(id: String) = RuntimeProfile.find(id) ?: error("Unknown profile $id")

    private fun yaml(resource: Any): String = Serialization.asYaml(resource)

    private fun snapshot(name: String) = Path.of("src/test/resources/snapshots/$name.yaml")

    private companion object {
        val HETZNER =
            PodProperties(
                imageRegistry = "ghcr.io/jevzo/ogcloud",
                platformVersion = "2.0.0",
                gatewayAddress = "ogcloud-gateway.ogcloud.svc:9443",
                gamePool = PodProperties.GamePool("cloud.ogwars.io/pool", "game", "cloud.ogwars.io/game", "true"),
            )
    }
}
