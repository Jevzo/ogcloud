package io.ogwars.cloud.controller.lifecycle

import io.ogwars.cloud.controller.TestValkey
import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.LifecycleProperties
import io.ogwars.cloud.controller.config.PodProperties
import io.ogwars.cloud.controller.kube.PodSpecBuilder
import io.ogwars.cloud.domain.audit.Actor
import io.ogwars.cloud.domain.crashloop.CrashLoopPolicy
import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.networkSettings
import io.ogwars.cloud.domain.server.LifecyclePolicy
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.livestate.ValkeyCrashFailureStore
import io.ogwars.cloud.livestate.ValkeyProblemStore
import io.ogwars.cloud.livestate.ValkeyServerStateStore
import io.ogwars.cloud.livestate.ValkeyUnsavedWorldStore
import java.util.UUID

/** The lifecycle wired on a real Valkey with recording fakes for Kubernetes and Kafka. */
class LifecycleFixture(
    groups: List<Group>,
    eulaAccepted: Boolean = true,
    maintenance: Boolean = false,
    val properties: LifecycleProperties = LifecycleProperties(),
) {
    val clock = MutableClock(T0)
    val servers = ValkeyServerStateStore(TestValkey.connection)
    val failures = ValkeyCrashFailureStore(TestValkey.connection)
    val unsaved = ValkeyUnsavedWorldStore(TestValkey.connection)
    val problems = ValkeyProblemStore(TestValkey.connection)
    val pods = RecordingPodGateway()
    val refusals = PodRefusals()
    val events = RecordingServerEvents()
    val groupStore = InMemoryGroupStore(groups)
    val network = InMemoryNetworkSettingsStore(settings(eulaAccepted, maintenance))
    val policy = LifecyclePolicy(properties.timeouts)
    val breaker = CrashLoopBreaker(failures, CrashLoopPolicy(properties.crashLoop), events, clock)
    val lifecycle = LifecycleService(servers, groupStore, network, pods, events, breaker, policy, clock)
    val builder =
        PodSpecBuilder(
            PodProperties("ghcr.io/jevzo/ogcloud", "2.0.0", "ogcloud-gateway.ogcloud.svc:9443"),
            BedrockProperties(),
        )

    init {
        TestValkey.flush()
    }

    fun removeGroup(id: GroupId) = groupStore.softDelete(id, clock.instant())

    fun request(group: Group): UUID {
        val id = UUID.randomUUID()
        lifecycle.request(id, group.id, group.type, group.profileId, Actor.system("test"))
        return id
    }

    fun server(id: UUID) = checkNotNull(servers.get(id)) { "Server $id has no record" }.value

    fun state(id: UUID) = servers.get(id)?.value?.state

    private fun settings(
        eulaAccepted: Boolean,
        maintenance: Boolean,
    ) = networkSettings(maintenance = maintenance, eulaAcceptedAt = if (eulaAccepted) T0 else null)
}
