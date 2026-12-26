package io.ogwars.cloud.api.groups

import io.ogwars.cloud.domain.common.KubernetesQuantity
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.group.GroupLimits
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.ImageOverride
import io.ogwars.cloud.domain.group.ResourceSpec
import io.ogwars.cloud.domain.group.ScalingPolicy
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.store.DeletedGroup
import io.ogwars.cloud.domain.store.Revisioned
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Duration
import java.time.Instant
import java.util.UUID

// Bounds in the contract let the forms mark a field before anything is sent; the domain checks them again (D-0331).
data class ScalingView(
    @field:Schema(minimum = "0", maximum = MAX_SERVERS)
    val minOnline: Int,
    @field:Schema(minimum = "0", maximum = MAX_SERVERS)
    val maxInstances: Int,
    @field:Schema(minimum = "1")
    val playersPerServer: Int,
    @field:Schema(minimum = "0", maximum = "1")
    val scaleUpThreshold: Double,
    @field:Schema(minimum = "0", maximum = "1")
    val scaleDownThreshold: Double,
    @field:Schema(minimum = "0", maximum = MAX_WAIT)
    val cooldownSeconds: Long,
) {
    fun toDomain() =
        ScalingPolicy(
            minOnline,
            maxInstances,
            playersPerServer,
            scaleUpThreshold,
            scaleDownThreshold,
            Duration.ofSeconds(cooldownSeconds),
        )
}

private const val MAX_SERVERS = "${GroupLimits.MAX_SERVERS}"
private const val MAX_WAIT = "${GroupLimits.MAX_WAIT_SECONDS}"

data class ResourcesView(
    @field:Schema(pattern = KubernetesQuantity.PATTERN)
    val memoryRequest: String,
    @field:Schema(pattern = KubernetesQuantity.PATTERN)
    val memoryLimit: String,
    @field:Schema(pattern = KubernetesQuantity.PATTERN)
    val cpuRequest: String,
    @field:Schema(pattern = KubernetesQuantity.PATTERN)
    val cpuLimit: String?,
) {
    fun toDomain() = ResourceSpec(memoryRequest, memoryLimit, cpuRequest, cpuLimit)
}

data class ImageView(
    val image: String,
    val pullSecretRef: String?,
) {
    fun toDomain() = ImageOverride(image, pullSecretRef)
}

/** The fields a caller sets; the type is fixed once the group exists. */
data class GroupSettings(
    val profileId: String,
    val scaling: ScalingView,
    @field:Schema(minimum = "0", maximum = MAX_WAIT)
    val drainTimeoutSeconds: Long,
    val maintenance: Boolean,
    val resources: ResourcesView,
    val jvmFlags: String,
    val image: ImageView?,
    @field:Schema(pattern = KubernetesQuantity.PATTERN)
    val storageSize: String?,
)

data class CreateGroupRequest(
    @field:Schema(pattern = GroupId.PATTERN)
    val id: String,
    val type: GroupType,
    val settings: GroupSettings,
)

data class UpdateGroupRequest(
    val settings: GroupSettings,
    /** The version read; a stale one is refused with 409 (D-0069). */
    val version: Long,
)

data class GroupView(
    val id: String,
    val type: GroupType,
    val settings: GroupSettings,
    /** The profile's server software and version, e.g. Paper 26.3. */
    val runtime: String,
    val version: Long,
)

data class MaintenanceRequest(
    val enabled: Boolean,
)

data class DeletedGroupView(
    val group: GroupView,
    val deletedAt: Instant,
)

data class RestartRequest(
    /** Servers replaced at once; the controller's default when absent. */
    @field:Schema(minimum = "1")
    val batchSize: Int?,
)

fun GroupSettings.toGroup(
    id: GroupId,
    type: GroupType,
    activeTemplateVersionId: UUID?,
) = Group(
    id = id,
    type = type,
    profileId = profileId,
    scaling = scaling.toDomain(),
    drainTimeout = Duration.ofSeconds(drainTimeoutSeconds),
    maintenance = maintenance,
    resources = resources.toDomain(),
    jvmFlags = jvmFlags,
    imageOverride = image?.toDomain(),
    storageSize = storageSize,
    activeTemplateVersionId = activeTemplateVersionId,
)

fun DeletedGroup.toView() = DeletedGroupView(group.toView(), deletedAt)

fun Revisioned<Group>.toView() =
    value.run {
        GroupView(
            id = id.value,
            type = type,
            settings =
                GroupSettings(
                    profileId = profileId,
                    scaling =
                        ScalingView(
                            scaling.minOnline,
                            scaling.maxInstances,
                            scaling.playersPerServer,
                            scaling.scaleUpThreshold,
                            scaling.scaleDownThreshold,
                            scaling.cooldown.seconds,
                        ),
                    drainTimeoutSeconds = drainTimeout.seconds,
                    maintenance = maintenance,
                    resources =
                        ResourcesView(
                            resources.memoryRequest,
                            resources.memoryLimit,
                            resources.cpuRequest,
                            resources.cpuLimit,
                        ),
                    jvmFlags = jvmFlags,
                    image = imageOverride?.let { ImageView(it.image, it.pullSecretRef) },
                    storageSize = storageSize,
                ),
            runtime = RuntimeProfile.displayNameOf(profileId),
            version = revision,
        )
    }
