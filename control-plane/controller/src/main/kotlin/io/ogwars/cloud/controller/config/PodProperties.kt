package io.ogwars.cloud.controller.config

import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.ImageOverride
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** How game server pods are built; the chart sets these per install (D-0019). */
@ConfigurationProperties("ogcloud.controller.pods")
data class PodProperties(
    /** Where OgCloud's images live, e.g. `ghcr.io/jevzo/ogcloud`. */
    val imageRegistry: String,
    /** The platform release; image tags end with it (D-0029). */
    val platformVersion: String,
    /** The gateway's in-cluster address, e.g. `ogcloud-gateway.ogcloud.svc:9443`. */
    val gatewayAddress: String,
    val namespace: String = "ogcloud-servers",
    val serviceAccount: String = "ogcloud-server",
    val gatewayAudience: String = "ogcloud-gateway",
    val gatewayTokenTtl: Duration = Duration.ofHours(1),
    val forwardingSecret: String = "ogcloud-forwarding",
    /** ConfigMap in [namespace] whose `ca.crt` is the internal CA pods verify the gateway with (D-0041). */
    val gatewayCaConfigMap: String = "ogcloud-internal-ca",
    /** Image prefixes a group's image override may use; empty forbids overrides. */
    val allowedImagePrefixes: List<String> = emptyList(),
    /** Secrets in [namespace] an image override may be pulled with. */
    val allowedPullSecrets: Set<String> = emptySet(),
    val staticStorageSize: String = "10Gi",
    val staticStorageClass: String? = null,
    /** What the template loader and the agent log: debug, info, warn or error. */
    val loaderLogLevel: String = "info",
    val terminationGracePeriod: Duration = Duration.ofSeconds(90),
    /** STATIC servers save what changed since the last time before they are gone (D-0323). */
    val staticTerminationGracePeriod: Duration = Duration.ofMinutes(10),
    /** How often a running STATIC server is saved; zero for never. */
    val staticSaveInterval: Duration = Duration.ofMinutes(30),
    /** The tainted game node pool on Hetzner (D-0047); unset on minikube. */
    val gamePool: GamePool? = null,
    val priorityClasses: PriorityClasses = PriorityClasses(),
) {
    fun gracePeriod(type: GroupType): Duration =
        if (type == GroupType.STATIC) staticTerminationGracePeriod else terminationGracePeriod

    /** A push gives up a moment before its pod is killed, so that the pod still says why. */
    fun pushTimeout(type: GroupType): Duration = gracePeriod(type) - PUSH_RESERVE

    init {
        require(minOf(terminationGracePeriod, staticTerminationGracePeriod) > PUSH_RESERVE) {
            "The termination grace periods must be over ${PUSH_RESERVE.seconds}s"
        }
        require(!staticSaveInterval.isNegative) { "staticSaveInterval must not be negative" }
        ImageOverride.checkPrefixes(allowedImagePrefixes)
        require(gatewayTokenTtl >= MIN_TOKEN_TTL) { "gatewayTokenTtl must be at least 10 minutes (Kubernetes minimum)" }
    }

    data class GamePool(
        val nodeLabel: String,
        val nodeLabelValue: String,
        val taintKey: String,
        val taintValue: String,
    )

    /** Ordered platform > proxies > default group > game (D-0056); the chart creates them. */
    data class PriorityClasses(
        val proxy: String = "ogcloud-proxy",
        val defaultGroup: String = "ogcloud-default-group",
        val game: String = "ogcloud-game",
    )

    private companion object {
        val MIN_TOKEN_TTL: Duration = Duration.ofMinutes(10)
        val PUSH_RESERVE: Duration = Duration.ofSeconds(10)
    }
}
