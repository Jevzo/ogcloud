package io.ogwars.cloud.controller.kube

import io.ogwars.cloud.contracts.PodEnv
import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.runtime.ProfileRole
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.server.Server
import io.fabric8.kubernetes.api.model.Container
import io.fabric8.kubernetes.api.model.ContainerBuilder
import io.fabric8.kubernetes.api.model.EnvVar
import io.fabric8.kubernetes.api.model.LocalObjectReference
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.api.model.Quantity
import io.fabric8.kubernetes.api.model.ResourceRequirements
import io.fabric8.kubernetes.api.model.ResourceRequirementsBuilder
import io.fabric8.kubernetes.api.model.SecurityContext
import io.fabric8.kubernetes.api.model.SecurityContextBuilder
import io.fabric8.kubernetes.api.model.Volume
import io.fabric8.kubernetes.api.model.VolumeBuilder
import io.fabric8.kubernetes.api.model.VolumeMount
import io.fabric8.kubernetes.api.model.VolumeMountBuilder
import java.time.Duration

/**
 * Turns a server into its pod: pure, so every field is covered by snapshot tests. Game pods hold no infrastructure
 * credentials, only a gateway token bound to the pod (D-0013), the forwarding tokens (D-0065) and, on proxies while
 * Bedrock is on, Floodgate's key (D-0286).
 */
class PodSpecBuilder(
    private val settings: PodProperties,
    private val bedrock: BedrockProperties,
) {
    fun pod(
        server: Server,
        group: Group,
        profile: RuntimeProfile,
        defaultGroupId: GroupId,
    ): Pod {
        require(server.groupId == group.id) { "Server ${server.id} belongs to ${server.groupId}, not ${group.id}" }
        require(server.profileId == profile.id) { "Server ${server.id} runs ${server.profileId}, not ${profile.id}" }
        val pool = settings.gamePool
        return PodBuilder()
            .withNewMetadata()
            .withName(server.podName)
            .withNamespace(settings.namespace)
            .withLabels<String, String>(labels(server, profile))
            // Empty when created; the lifecycle service flips it while players are online (D-0047).
            .withAnnotations<String, String>(mapOf(PodLabels.SAFE_TO_EVICT to (server.players == 0).toString()))
            .endMetadata()
            .withNewSpec()
            .withRestartPolicy("Never")
            .withServiceAccountName(settings.serviceAccount)
            .withAutomountServiceAccountToken(false)
            .withEnableServiceLinks(false)
            .withPriorityClassName(priorityClass(group, defaultGroupId))
            .withTerminationGracePeriodSeconds(settings.gracePeriod(group.type).seconds)
            .withNewSecurityContext()
            .withRunAsNonRoot(true)
            .withRunAsUser(IMAGE_UID)
            .withRunAsGroup(IMAGE_UID)
            .withFsGroup(IMAGE_UID)
            // Else every start touches all files of a world, and the agent takes each of them for changed.
            .withFsGroupChangePolicy("OnRootMismatch")
            .withNewSeccompProfile()
            .withType("RuntimeDefault")
            .endSeccompProfile()
            .endSecurityContext()
            .withInitContainers(templateLoader(server, profile), templateAgent(server))
            .withContainers(serverContainer(server, group, profile))
            .withVolumes(volumes(group))
            .withImagePullSecrets(listOfNotNull(pullSecret(group)?.let(::LocalObjectReference)))
            .apply {
                if (pool != null) {
                    addNewToleration()
                        .withKey(
                            pool.taintKey,
                        ).withValue(pool.taintValue)
                        .withEffect("NoSchedule")
                        .endToleration()
                    withNewAffinity()
                        .withNewNodeAffinity()
                        .withNewRequiredDuringSchedulingIgnoredDuringExecution()
                        .addNewNodeSelectorTerm()
                        .addNewMatchExpression()
                        .withKey(pool.nodeLabel)
                        .withOperator("In")
                        .withValues(pool.nodeLabelValue)
                        .endMatchExpression()
                        .endNodeSelectorTerm()
                        .endRequiredDuringSchedulingIgnoredDuringExecution()
                        .endNodeAffinity()
                        .endAffinity()
                }
            }.endSpec()
            .build()
    }

    /** The volume that keeps a STATIC group's files across restarts; one per group. */
    fun staticVolumeClaim(group: Group): PersistentVolumeClaim {
        require(group.type == GroupType.STATIC) { "Only STATIC groups have a volume, not ${group.id}" }
        return PersistentVolumeClaimBuilder()
            .withNewMetadata()
            .withName(staticClaimName(group.id))
            .withNamespace(settings.namespace)
            .withLabels<String, String>(
                mapOf(PodLabels.GROUP to group.id.value, PodLabels.MANAGED_BY to PodLabels.CONTROLLER_NAME),
            ).endMetadata()
            .withNewSpec()
            .withAccessModes("ReadWriteOnce")
            .withStorageClassName(settings.staticStorageClass)
            .withNewResources()
            .withRequests<String, Quantity>(
                mapOf("storage" to Quantity(group.storageSize ?: settings.staticStorageSize)),
            ).endResources()
            .endSpec()
            .build()
    }

    fun image(
        group: Group,
        profile: RuntimeProfile,
    ): String {
        val override =
            group.imageOverride ?: return platformImage(profile.platform.name.lowercase(), "${profile.version}-")
        require(override.isAllowed(settings.allowedImagePrefixes)) {
            "Image ${override.image} of group ${group.id} is not in the allowed image prefixes"
        }
        return override.image
    }

    private fun pullSecret(group: Group): String? {
        val name = group.imageOverride?.pullSecretRef ?: return null
        require(name in settings.allowedPullSecrets) {
            "Pull secret $name of group ${group.id} is not in the allowed pull secrets"
        }
        return name
    }

    private fun labels(
        server: Server,
        profile: RuntimeProfile,
    ) = mapOf(
        PodLabels.NAME to PodLabels.SERVER_NAME,
        PodLabels.MANAGED_BY to PodLabels.CONTROLLER_NAME,
        PodLabels.SERVER_ID to server.id.toString(),
        PodLabels.GROUP to server.groupId.value,
        PodLabels.GROUP_TYPE to server.groupType.name.lowercase(),
        PodLabels.PROFILE to server.profileId,
        PodLabels.ROLE to profile.role.name.lowercase(),
    )

    private fun priorityClass(
        group: Group,
        defaultGroupId: GroupId,
    ): String =
        when {
            group.type == GroupType.PROXY -> settings.priorityClasses.proxy
            group.id == defaultGroupId -> settings.priorityClasses.defaultGroup
            else -> settings.priorityClasses.game
        }

    private fun serverContainer(
        server: Server,
        group: Group,
        profile: RuntimeProfile,
    ): Container =
        ContainerBuilder()
            .withName(PodLayout.SERVER_CONTAINER)
            .withImage(image(group, profile))
            .withEnv(
                identityEnv(server) +
                    EnvVar(PodEnv.JVM_FLAGS, group.jvmFlags, null) +
                    EnvVar(PodEnv.MAX_PLAYERS, group.scaling.playersPerServer.toString(), null) +
                    EnvVar(
                        PodEnv.FORWARDING_TOKENS_FILE,
                        "${PodLayout.FORWARDING_PATH}/${FabricForwardingSecretReader.TOKENS_KEY}",
                        null,
                    ) + proxyEnv(group),
            ).addNewPort()
            .withName(MINECRAFT_PORT_NAME)
            .withContainerPort(PodLayout.MINECRAFT_PORT)
            .withProtocol("TCP")
            .endPort()
            // Readiness only: a bare pod never restarts, and a hung server is caught by its missing heartbeat.
            .withNewReadinessProbe()
            .withNewTcpSocket()
            .withNewPort(MINECRAFT_PORT_NAME)
            .endTcpSocket()
            .withPeriodSeconds(PROBE_PERIOD_SECONDS)
            .endReadinessProbe()
            .withResources(resources(group))
            .withSecurityContext(restricted())
            .withVolumeMounts(
                listOfNotNull(
                    mount(DATA_VOLUME, PodLayout.DATA_PATH),
                    mount(TMP_VOLUME, PodLayout.TMP_PATH),
                    mount(GATEWAY_TOKEN_VOLUME, PodLayout.GATEWAY_TOKEN_PATH, readOnly = true),
                    mount(FORWARDING_VOLUME, PodLayout.FORWARDING_PATH, readOnly = true),
                    mount(FLOODGATE_VOLUME, PodLayout.FLOODGATE_PATH, readOnly = true).takeIf { runsFloodgate(group) },
                ),
            ).build()

    // Backends run third-party plugins and never see the key: it signs in anyone as any Bedrock player.
    private fun runsFloodgate(group: Group) = bedrock.enabled && group.type == GroupType.PROXY

    // Velocity's config names one secret file, which the entrypoint fills with the newest token (D-0065).
    private fun proxyEnv(group: Group): List<EnvVar> =
        if (group.type == GroupType.PROXY) {
            listOf(EnvVar(PodEnv.FORWARDING_SECRET_FILE, PodLayout.FORWARDING_SECRET_FILE, null))
        } else {
            emptyList()
        }

    private fun templateLoader(
        server: Server,
        profile: RuntimeProfile,
    ): Container =
        // It asks the gateway for the template (D-0081) and applies the profile's overlays (D-0119).
        templateContainer(
            PodLayout.LOADER_CONTAINER,
            "load",
            server,
            listOf(EnvVar(PodEnv.PROFILE_ID, profile.id, null)),
        ).build()

    // A native sidecar (restartPolicy Always) is stopped only after the server container exited, so its push on
    // shutdown sees the saved files.
    // STATIC servers push their files on shutdown, so their template survives the volume (D-0042).
    private fun templateAgent(server: Server): Container =
        templateContainer(
            PodLayout.AGENT_CONTAINER,
            "agent",
            server,
            listOfNotNull(
                EnvVar(PodEnv.PUSH_ON_SHUTDOWN, (server.groupType == GroupType.STATIC).toString(), null),
                seconds(PodEnv.PUSH_TIMEOUT, settings.pushTimeout(server.groupType)),
                saveInterval(server),
            ),
        ).withRestartPolicy("Always").build()

    /** Runs [command] of the template loader's image beside the server's files. */
    private fun templateContainer(
        name: String,
        command: String,
        server: Server,
        env: List<EnvVar>,
    ): ContainerBuilder =
        ContainerBuilder()
            .withName(name)
            .withImage(platformImage(TEMPLATE_LOADER_IMAGE))
            .withArgs(command)
            .withEnv(loaderEnv(server) + env)
            .withResources(sidecarMemory(server).resources())
            .withSecurityContext(restricted())
            .withVolumeMounts(
                mount(DATA_VOLUME, PodLayout.DATA_PATH),
                mount(GATEWAY_TOKEN_VOLUME, PodLayout.GATEWAY_TOKEN_PATH, readOnly = true),
            )

    /** Only STATIC servers are saved while they run (D-0323); an unset interval means never. */
    private fun saveInterval(server: Server): EnvVar? =
        settings.staticSaveInterval
            .takeIf { server.groupType == GroupType.STATIC && !it.isZero }
            ?.let { seconds(PodEnv.SAVE_INTERVAL, it) }

    private fun seconds(
        name: String,
        duration: Duration,
    ) = EnvVar(name, "${duration.toSeconds()}s", null)

    private fun volumes(group: Group): List<Volume> {
        val data =
            if (group.type == GroupType.STATIC) {
                VolumeBuilder()
                    .withName(
                        DATA_VOLUME,
                    ).withNewPersistentVolumeClaim(staticClaimName(group.id), false)
                    .build()
            } else {
                VolumeBuilder()
                    .withName(DATA_VOLUME)
                    .withNewEmptyDir()
                    .endEmptyDir()
                    .build()
            }
        return listOfNotNull(
            data,
            VolumeBuilder()
                .withName(TMP_VOLUME)
                .withNewEmptyDir()
                .endEmptyDir()
                .build(),
            VolumeBuilder()
                .withName(GATEWAY_TOKEN_VOLUME)
                .withNewProjected()
                .addNewSource()
                .withNewServiceAccountToken()
                .withAudience(settings.gatewayAudience)
                .withExpirationSeconds(settings.gatewayTokenTtl.seconds)
                .withPath(PodLayout.GATEWAY_TOKEN_FILE)
                .endServiceAccountToken()
                .endSource()
                .addNewSource()
                .withNewConfigMap()
                .withName(settings.gatewayCaConfigMap)
                .addNewItem()
                .withKey(PodLayout.GATEWAY_CA_FILE)
                .withPath(PodLayout.GATEWAY_CA_FILE)
                .endItem()
                .endConfigMap()
                .endSource()
                .endProjected()
                .build(),
            secretVolume(FORWARDING_VOLUME, settings.forwardingSecret),
            secretVolume(FLOODGATE_VOLUME, bedrock.floodgateSecret).takeIf { runsFloodgate(group) },
        )
    }

    private fun secretVolume(
        volume: String,
        secret: String,
    ): Volume =
        VolumeBuilder()
            .withName(volume)
            .withNewSecret()
            .withSecretName(secret)
            .withDefaultMode(SECRET_FILE_MODE)
            .endSecret()
            .build()

    private fun loaderEnv(server: Server): List<EnvVar> =
        identityEnv(server) +
            EnvVar(PodEnv.LOADER_LOG_LEVEL, settings.loaderLogLevel, null) +
            EnvVar(GO_MEMORY_LIMIT, sidecarMemory(server).heap, null)

    /** The names of all parts of a world are in memory, 260,000 for a terabyte (D-0323); only STATIC servers grow so large. */
    private fun sidecarMemory(server: Server) =
        if (server.groupType == GroupType.STATIC) SidecarMemory.WORLD else SidecarMemory.TEMPLATE

    private fun identityEnv(server: Server): List<EnvVar> =
        listOf(
            EnvVar(PodEnv.SERVER_ID, server.id.toString(), null),
            EnvVar(PodEnv.GROUP_ID, server.groupId.value, null),
            EnvVar(PodEnv.GROUP_TYPE, server.groupType.name, null),
            EnvVar(PodEnv.GATEWAY_ADDRESS, settings.gatewayAddress, null),
            EnvVar(PodEnv.GATEWAY_TOKEN_FILE, "${PodLayout.GATEWAY_TOKEN_PATH}/${PodLayout.GATEWAY_TOKEN_FILE}", null),
            EnvVar(PodEnv.GATEWAY_CA_FILE, "${PodLayout.GATEWAY_TOKEN_PATH}/${PodLayout.GATEWAY_CA_FILE}", null),
        )

    private fun resources(group: Group): ResourceRequirements {
        val spec = group.resources
        val limits =
            mapOf("memory" to Quantity(spec.memoryLimit)) +
                spec.cpuLimit?.let { mapOf("cpu" to Quantity(it)) }.orEmpty()
        return ResourceRequirementsBuilder()
            .withRequests<String, Quantity>(
                mapOf(
                    "memory" to Quantity(spec.memoryRequest),
                    "cpu" to Quantity(spec.cpuRequest),
                ),
            ).withLimits<String, Quantity>(limits)
            .build()
    }

    private fun restricted(): SecurityContext =
        SecurityContextBuilder()
            .withAllowPrivilegeEscalation(false)
            .withReadOnlyRootFilesystem(true)
            .withNewCapabilities()
            .withDrop("ALL")
            .endCapabilities()
            .build()

    private fun mount(
        volume: String,
        path: String,
        readOnly: Boolean = false,
    ): VolumeMount =
        VolumeMountBuilder()
            .withName(volume)
            .withMountPath(path)
            .withReadOnly(readOnly)
            .build()

    /** OgCloud images are tagged with the platform version, server images prefixed by their Minecraft version. */
    private fun platformImage(
        name: String,
        tagPrefix: String = "",
    ) = "${settings.imageRegistry}/$name:$tagPrefix${settings.platformVersion}"

    companion object {
        fun staticClaimName(groupId: GroupId) = "static-$groupId"

        /** OgCloud's images run as this user and group (T-0508). */
        private const val IMAGE_UID = 1000L
        private const val MINECRAFT_PORT_NAME = "minecraft"
        private const val TEMPLATE_LOADER_IMAGE = "template-loader"
        private const val DATA_VOLUME = "data"
        private const val TMP_VOLUME = "tmp"
        private const val GATEWAY_TOKEN_VOLUME = "gateway-token"
        private const val FORWARDING_VOLUME = "forwarding"
        private const val FLOODGATE_VOLUME = "floodgate"
        private const val PROBE_PERIOD_SECONDS = 5
        private const val SECRET_FILE_MODE = 0b100_100_000 // 0440: readable by the server's group only

        // Go's own variable. Several parts of a world are in memory at once, and Go takes more than it needs unless told.
        private const val GO_MEMORY_LIMIT = "GOMEMLIMIT"
    }

    /** What the loader and the agent may use, and how much of it Go keeps to by itself. */
    private enum class SidecarMemory(
        val limit: String,
        val heap: String,
    ) {
        TEMPLATE("256Mi", "200MiB"),
        WORLD("512Mi", "400MiB"),
        ;

        fun resources(): ResourceRequirements =
            ResourceRequirementsBuilder()
                .withRequests<String, Quantity>(mapOf("memory" to Quantity("64Mi"), "cpu" to Quantity("50m")))
                .withLimits<String, Quantity>(mapOf("memory" to Quantity(limit)))
                .build()
    }
}
