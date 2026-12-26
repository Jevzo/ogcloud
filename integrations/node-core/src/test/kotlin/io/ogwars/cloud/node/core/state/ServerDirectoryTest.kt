package io.ogwars.cloud.node.core.state

import io.ogwars.cloud.contracts.events.v1.GroupType
import io.ogwars.cloud.contracts.events.v1.ServerLifecycleChanged
import io.ogwars.cloud.contracts.events.v1.ServerState
import io.ogwars.cloud.contracts.node.v1.ServerInfo
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ServerDirectoryTest {
    private val events = mutableListOf<String>()
    private val directory =
        ServerDirectory(
            object : ServerDirectory.Listener {
                override fun registered(backend: Backend) {
                    events += "+${backend.id}"
                }

                override fun unregistered(backend: Backend) {
                    events += "-${backend.id}"
                }
            },
        )

    private fun info(
        id: String,
        state: ServerState = ServerState.SERVER_STATE_RUNNING,
        type: GroupType = GroupType.GROUP_TYPE_DYNAMIC,
        host: String = "10.0.0.1",
    ) = ServerInfo
        .newBuilder()
        .setServerId(id)
        .setDisplayName("lobby-$id")
        .setGroupId("lobby")
        .setGroupType(type)
        .setState(state)
        .setHost(host)
        .setPort(25565)
        .setMaxPlayers(50)
        .build()

    private fun event(
        id: String,
        state: ServerState,
        host: String = "10.0.0.1",
    ) = ServerLifecycleChanged
        .newBuilder()
        .setServerId(id)
        .setDisplayName("lobby-$id")
        .setGroupId("lobby")
        .setGroupType(GroupType.GROUP_TYPE_DYNAMIC)
        .setState(state)
        .setHost(host)
        .setPort(25565)
        .build()

    @Test
    fun `the welcome registers running backends with an address, never proxies or pending servers`() {
        directory.reset(
            listOf(
                info("a"),
                info("b", state = ServerState.SERVER_STATE_STARTING),
                info("c", host = ""),
                info("p", type = GroupType.GROUP_TYPE_PROXY),
                info("d", state = ServerState.SERVER_STATE_DRAINING),
            ),
        )

        events shouldContainExactly listOf("+a", "+d")
        directory["d"]?.draining shouldBe true
    }

    @Test
    fun `lifecycle events add, drain and remove backends, two lists that miss one drop it`() {
        directory.reset(listOf(info("a")))
        directory.apply(event("b", ServerState.SERVER_STATE_RUNNING))
        directory.apply(event("b", ServerState.SERVER_STATE_DRAINING))
        directory.apply(event("a", ServerState.SERVER_STATE_STOPPING))
        directory.apply(event("b", ServerState.SERVER_STATE_RUNNING, host = "10.0.0.2"))
        directory.reset(listOf(info("c")))
        directory.reconcile(listOf(info("c")), directory.changes())

        events shouldContainExactly listOf("+a", "+b", "-a", "+b", "+c", "-b")
        directory.all().map { it.id } shouldContainExactly listOf("c")
    }

    @Test
    fun `a full list repairs what lost events left wrong`() {
        directory.reset(listOf(info("gone"), info("draining")))

        val list = listOf(info("new"), info("draining", state = ServerState.SERVER_STATE_DRAINING))
        directory.reconcile(list, directory.changes())
        directory.reconcile(list, directory.changes())

        events shouldContainExactly listOf("+gone", "+draining", "+new", "-gone")
        directory["draining"]?.draining shouldBe true
    }

    @Test
    fun `an event that came while a list was on its way wins over it, as does a list asked for later`() {
        directory.reset(listOf(info("stopped")))
        val asked = directory.changes()
        directory.apply(event("stopped", ServerState.SERVER_STATE_STOPPED))
        directory.apply(event("started", ServerState.SERVER_STATE_RUNNING))
        val askedLater = directory.changes()

        directory.reconcile(listOf(info("stopped")), asked)
        directory.all().map { it.id } shouldContainExactly listOf("started")

        directory.reconcile(listOf(info("started"), info("late")), askedLater)
        directory.reconcile(listOf(info("stopped")), asked)
        directory.all().map { it.id }.sorted() shouldContainExactly listOf("late", "started")
    }

    // The controller restores lost records as starting, and each server's next heartbeat makes it running again.
    @Test
    fun `servers whose records come back one by one stay`() {
        directory.reset(listOf(info("a"), info("b"), info("c")))
        val rebuilding = listOf(info("a"), info("b", state = ServerState.SERVER_STATE_STARTING))

        directory.reconcile(rebuilding, directory.changes())
        directory.reconcile(rebuilding + info("c", state = ServerState.SERVER_STATE_STARTING), directory.changes())
        directory.reconcile(rebuilding, directory.changes())

        events shouldContainExactly listOf("+a", "+b", "+c")
    }

    @Test
    fun `an empty list means that Valkey lost its records, not that every server is gone`() {
        directory.reset(listOf(info("a")))

        directory.reconcile(emptyList(), directory.changes())

        directory.all().map { it.id } shouldContainExactly listOf("a")
    }

    // The gateway says so in the Welcome too, when a proxy reconnects just then.
    @Test
    fun `a welcome amid lost records keeps the backends as well`() {
        directory.reset(listOf(info("a"), info("b")))

        directory.reset(emptyList())
        directory.reset(listOf(info("a")))

        directory.all().map { it.id }.sorted() shouldContainExactly listOf("a", "b")
    }
}
