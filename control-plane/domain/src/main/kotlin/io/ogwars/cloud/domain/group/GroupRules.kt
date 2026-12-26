package io.ogwars.cloud.domain.group

import io.ogwars.cloud.domain.common.KubernetesQuantity
import io.ogwars.cloud.domain.runtime.ProfileRole
import io.ogwars.cloud.domain.runtime.RuntimeProfile

/**
 * Everything a group has to keep to when it is saved; one stored before a rule still loads. The operator names the
 * [allowedImagePrefixes] its own image may start with and the [allowedPullSecrets] it may be pulled with (D-0327).
 */
class GroupRules(
    private val allowedImagePrefixes: List<String>,
    private val allowedPullSecrets: Set<String>,
) {
    init {
        ImageOverride.checkPrefixes(allowedImagePrefixes)
    }

    fun check(group: Group) {
        val profile =
            requireNotNull(RuntimeProfile.find(group.profileId)) { "Unknown runtime profile '${group.profileId}'" }
        require((group.type == GroupType.PROXY) == (profile.role == ProfileRole.PROXY)) {
            "A ${group.type} group cannot run the ${profile.role} profile ${profile.id}"
        }
        group.imageOverride?.let(::checkImage)
        GroupLimits.check(group)
        JvmFlags.check(group.jvmFlags)
        checkResources(group, profile)
    }

    private fun checkImage(override: ImageOverride) {
        require(override.isAllowed(allowedImagePrefixes)) {
            "Image ${override.image} is not allowed; allowed prefixes: $allowedImagePrefixes"
        }
        require(override.pullSecretRef == null || override.pullSecretRef in allowedPullSecrets) {
            "Pull secret ${override.pullSecretRef} is not allowed; allowed secrets: $allowedPullSecrets"
        }
    }

    /** Refuses what Kubernetes would, since such a group saves without a word and its servers never start (D-0301). */
    private fun checkResources(
        group: Group,
        profile: RuntimeProfile,
    ) {
        val resources = group.resources
        val memoryLimit = bytes("memoryLimit", resources.memoryLimit)
        require(bytes("memoryRequest", resources.memoryRequest) <= memoryLimit) {
            "memoryRequest must not exceed memoryLimit"
        }
        profile.minimumMemoryBytes?.let { minimum ->
            require(memoryLimit >= minimum) {
                val platform = profile.platform.name.lowercase()
                "A $platform group needs a memoryLimit of at least ${KubernetesQuantity.format(minimum)}"
            }
        }
        val cpuRequest = millicores("cpuRequest", resources.cpuRequest)
        resources.cpuLimit?.let { limit ->
            require(cpuRequest <= millicores("cpuLimit", limit)) { "cpuRequest must not exceed cpuLimit" }
        }
        group.storageSize?.let { size ->
            require(bytes("storageSize", size) > 0) { "storageSize must be more than zero" }
        }
    }

    private fun bytes(
        field: String,
        quantity: String,
    ): Long =
        requireNotNull(KubernetesQuantity.bytes(quantity)) { "$field '$quantity' is not a size such as 512Mi or 10Gi" }

    private fun millicores(
        field: String,
        quantity: String,
    ): Long =
        requireNotNull(KubernetesQuantity.millicores(quantity)) {
            "$field '$quantity' is not a CPU amount such as 500m or 2"
        }
}
