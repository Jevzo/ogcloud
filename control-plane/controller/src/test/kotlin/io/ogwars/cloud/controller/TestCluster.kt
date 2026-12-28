package io.ogwars.cloud.controller

import io.ogwars.cloud.controller.kube.PodLabels
import io.ogwars.cloud.controller.kube.PodLayout
import io.fabric8.kubernetes.api.model.NamespaceBuilder
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.api.model.ServiceAccountBuilder
import io.fabric8.kubernetes.client.Config
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import io.fabric8.kubernetes.client.dsl.base.PatchContext
import io.fabric8.kubernetes.client.dsl.base.PatchType
import org.testcontainers.k3s.K3sContainer
import org.testcontainers.utility.DockerImageName
import java.util.UUID

/** Pinned in testing/images.properties (D-0113). */
val K3S_IMAGE: String = System.getProperty("ogcloud.image.k3s")

/**
 * Starts k3s with shared mounts. Else the kubelet mounts its directory over itself while it renames its pod-resources
 * socket in there, and exits when the one meets the other: "invalid cross-device link".
 */
private const val START_SHARED = "mount --make-rshared / && exec /bin/k3s \"$@\""

/** One k3s cluster per test JVM; starting it is the slow part, so test classes share it. */
object TestCluster {
    private val k3s: K3sContainer by lazy {
        K3sContainer(DockerImageName.parse(K3S_IMAGE)).also { container ->
            container.withCreateContainerCmdModifier { it.withEntrypoint("sh", "-c", START_SHARED, "k3s") }
            container.start()
        }
    }

    val config: Config by lazy { Config.fromKubeconfig(k3s.kubeConfigYaml) }

    fun client(): KubernetesClient = KubernetesClientBuilder().withConfig(config).build()

    fun createNamespace(name: String) {
        client().use { client ->
            client
                .namespaces()
                .resource(
                    NamespaceBuilder()
                        .withNewMetadata()
                        .withName(name)
                        .endMetadata()
                        .build(),
                ).serverSideApply()
        }
    }

    /** A namespace where bare pods of a server can be created: it needs the service account they reference. */
    fun createServerNamespace(name: String) {
        createNamespace(name)
        client().use { client ->
            client
                .serviceAccounts()
                .inNamespace(name)
                .resource(
                    ServiceAccountBuilder()
                        .withNewMetadata()
                        .withName(SERVER_ACCOUNT)
                        .endMetadata()
                        .build(),
                ).serverSideApply()
        }
    }

    /** A pod labelled like a server's; its image never pulls, so it stays pending but gets scheduled. */
    fun serverPod(
        namespace: String,
        name: String,
        serverId: UUID,
        extraLabels: Map<String, String> = emptyMap(),
    ): Pod =
        PodBuilder()
            .withNewMetadata()
            .withName(name)
            .withNamespace(namespace)
            .withLabels<String, String>(
                mapOf(PodLabels.MANAGED_BY to PodLabels.CONTROLLER_NAME, PodLabels.SERVER_ID to serverId.toString()) +
                    extraLabels,
            ).endMetadata()
            .withNewSpec()
            .withServiceAccountName(SERVER_ACCOUNT)
            .withRestartPolicy("Never")
            .addNewContainer()
            .withName(PodLayout.SERVER_CONTAINER)
            .withImage("registry.invalid/ogcloud/never:0")
            .endContainer()
            .endSpec()
            .build()

    fun setUnschedulable(
        client: KubernetesClient,
        node: String,
        unschedulable: Boolean,
    ) {
        client
            .nodes()
            .withName(
                node,
            ).patch(PatchContext.of(PatchType.JSON_MERGE), """{"spec":{"unschedulable":$unschedulable}}""")
    }

    private const val SERVER_ACCOUNT = "ogcloud-server"
}
