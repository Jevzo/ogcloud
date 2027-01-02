package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.core.FakeCloud
import io.ogwars.cloud.examples.core.TestClock
import io.ogwars.cloud.examples.core.TestDatabase
import io.ogwars.cloud.examples.core.text.Texts
import com.velocitypowered.api.command.RawCommand
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.proxy.player.TabListEntry
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.proxy.server.ServerInfo
import io.mockk.every
import io.mockk.mockk
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Optional
import java.util.UUID
import java.util.random.RandomGenerator

/** Somebody at the keyboard, on whichever proxy they came through. */
class TestPlayer(
    val name: String,
    private val proxy: TestProxy,
    private val permissions: Set<String>,
    val id: UUID,
) {
    private val received = mutableListOf<Component>()
    var server: String? = null

    /** What the tablist says for others, by their id. */
    val tablist = mutableMapOf<UUID, Component?>()

    internal val player =
        mockk<Player> {
            every { uniqueId } returns id
            every { username } returns name
            every { isActive } returns true
            every { hasPermission(any<String>()) } answers { firstArg<String>() in permissions }
            every { sendMessage(any<Component>()) } answers { received += firstArg<Component>() }
            every { currentServer } answers {
                Optional.ofNullable(server).map { at ->
                    mockk<ServerConnection> { every { serverInfo } returns info(at) }
                }
            }
            every { tabList.entries } answers {
                tablist.keys.map { other ->
                    mockk { every { profile.name } returns proxy.network.names.getValue(other) }
                }
            }
            every { tabList.getEntry(any()) } answers
                { Optional.ofNullable(firstArg<UUID>().takeIf { it in tablist }).map(::entry) }
        }

    /** What they have read since the last time. */
    fun read(): List<String> = received.map(PLAIN::serialize).also { received.clear() }

    /** The commands behind the buttons they got to see, since the last [read]. */
    fun buttons(): List<String> = received.flatMap(::commands)

    fun types(line: String) {
        val (name, rest) = line.removePrefix("/").split(" ", limit = 2).let { it.first() to it.getOrElse(1) { "" } }
        when (
            val command =
                proxy.modules.commands.entries
                    .first { name in it.key }
                    .value
        ) {
            is SimpleCommand -> {
                command.execute(invocation(rest))
            }

            is RawCommand -> {
                command.execute(
                    mockk {
                        every { source() } returns player
                        every { arguments() } returns rest
                    },
                )
            }

            else -> {
                error("$command is no command of this plugin")
            }
        }
    }

    fun tabs(line: String): List<String> {
        val (name, rest) = line.removePrefix("/").split(" ", limit = 2)
        val command =
            proxy.modules.commands.entries
                .first { name in it.key }
                .value as SimpleCommand
        return command.suggestAsync(invocation(rest)).join()
    }

    /** Goes to a server as Velocity has them go, and answers where they ended. */
    fun goes(to: String): String? {
        val from = server
        if (from != null) {
            val event = ServerPreConnectEvent(player, registered(to), registered(from))
            proxy.listeners.onServerPreConnect(event)
            val goes =
                event.result.server
                    .orElse(null)
                    ?.serverInfo
                    ?.name ?: return from
            arrives(goes)
        } else {
            arrives(to)
        }
        return server
    }

    private fun arrives(at: String) {
        server = at
        proxy.network.cloud.whereabouts[id] = at
        proxy.modules.moved(player, at)
    }

    fun leaves() {
        proxy.players -= this
        proxy.network.cloud.whereabouts -= id
        proxy.modules.left(player)
    }

    private fun invocation(rest: String): SimpleCommand.Invocation =
        mockk {
            every { source() } returns player
            every { arguments() } returns if (rest.isEmpty()) emptyArray() else rest.split(" ").toTypedArray()
        }

    private fun entry(other: UUID): TabListEntry =
        mockk {
            every { displayNameComponent } answers { Optional.ofNullable(tablist[other]) }
            every { setDisplayName(any()) } answers {
                tablist[other] = firstArg()
                self as TabListEntry
            }
        }

    private fun commands(text: Component): List<String> =
        listOfNotNull(text.clickEvent()?.let { (it.payload() as ClickEvent.Payload.Text).value() }) +
            text.children().flatMap(::commands)

    companion object {
        val PLAIN = PlainTextComponentSerializer.plainText()

        fun info(name: String) = ServerInfo(name, InetSocketAddress.createUnresolved("10.0.0.1", 25565))

        fun registered(name: String): RegisteredServer = mockk { every { serverInfo } returns info(name) }
    }
}

class TestProxy(
    val network: TestProxies,
    id: String,
) {
    val players = mutableListOf<TestPlayer>()
    private val proxy =
        mockk<ProxyServer> {
            every { allPlayers } answers { players.map { it.player } }
            every { getPlayer(any<UUID>()) } answers {
                Optional.ofNullable(players.find { it.id == firstArg<UUID>() }?.player)
            }
            every { getServer(any()) } answers { Optional.of(TestPlayer.registered(firstArg())) }
        }
    private val hub =
        Hub(
            proxy,
            network.cloud.proxy(id),
            network.database,
            Texts.read(Files.createTempDirectory("texts"), NetworkProxy::class.java),
            network.clock,
            RandomGenerator.of("Random"),
            "lobby",
        )
    internal val modules = NetworkModules(hub)
    internal val listeners = NetworkListeners(modules)

    fun joins(
        name: String,
        vararg permissions: String,
        id: UUID = UUID.randomUUID(),
        at: String = "l-1",
    ): TestPlayer {
        network.names[id] = name
        val player = TestPlayer(name, this, permissions.toSet(), id)
        players += player
        modules.arrived(player.player).join()
        player.goes(at)
        return player
    }

    /** Lets the tasks that run every so often run once. */
    fun tick() = modules.tasks.forEach { (_, task) -> task.run() }
}

/** Two proxies of a network over one database. */
class TestProxies {
    val cloud = FakeCloud()
    val clock = TestClock()
    val database = TestDatabase.migrated()
    val names = mutableMapOf<UUID, String>()
    val first = TestProxy(this, "p-1")
    val second = TestProxy(this, "p-2")

    init {
        cloud.add("l-1", "lobby", 50)
        cloud.onTransfer = { player, server ->
            (first.players + second.players).find { it.id == player }?.goes(server)
        }
    }

    fun tick() {
        first.tick()
        second.tick()
    }

    fun befriend(
        player: TestPlayer,
        vararg others: TestPlayer,
    ) {
        others.forEach {
            it.types("/friend add ${player.name}")
            player.types("/friend accept ${it.name}")
        }
        (others.toList() + player).forEach(TestPlayer::read)
    }
}
