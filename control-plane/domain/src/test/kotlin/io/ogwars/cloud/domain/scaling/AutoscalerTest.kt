package io.ogwars.cloud.domain.scaling

import io.ogwars.cloud.domain.group.Group
import io.ogwars.cloud.domain.group.GroupType
import io.ogwars.cloud.domain.group.group
import io.ogwars.cloud.domain.group.scaling
import io.ogwars.cloud.domain.scaling.ScalingDecision.Drain
import io.ogwars.cloud.domain.scaling.ScalingDecision.Start
import io.ogwars.cloud.domain.scaling.ScalingDecision.Undrain
import io.ogwars.cloud.domain.scaling.ScalingReason.LOAD
import io.ogwars.cloud.domain.scaling.ScalingReason.MIN_ONLINE
import io.ogwars.cloud.domain.scaling.ScalingReason.SCALE_DOWN
import io.ogwars.cloud.domain.scaling.ScalingReason.STATIC
import io.ogwars.cloud.domain.server.GameState
import io.ogwars.cloud.domain.server.Server
import io.ogwars.cloud.domain.server.ServerState
import io.ogwars.cloud.domain.server.T0
import io.ogwars.cloud.domain.server.server
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class AutoscalerTest {
    private val autoscaler = Autoscaler()

    private fun decide(
        group: Group,
        vararg servers: Server,
        lastScaledAt: Instant? = null,
        networkMaintenance: Boolean = false,
        paused: Boolean = false,
        rolling: Boolean = false,
    ) = autoscaler.decide(
        GroupSnapshot(group, servers.toList(), lastScaledAt, networkMaintenance, paused, rolling),
        T0,
    )

    private fun id(n: Int): UUID = UUID(0, n.toLong())

    @Nested
    inner class Skips {
        @Test
        fun `nothing happens during network or group maintenance, cooldown or a crash-loop pause`() {
            val empty = group(scaling = scaling(min = 2))

            decide(empty, networkMaintenance = true).shouldBeEmpty()
            decide(group(scaling = scaling(min = 2), maintenance = true)).shouldBeEmpty()
            decide(empty, lastScaledAt = T0.minusSeconds(59)).shouldBeEmpty()
            decide(empty, paused = true).shouldBeEmpty()
            decide(empty, lastScaledAt = T0.minusSeconds(60)) shouldContainExactly List(2) { Start(MIN_ONLINE) }
        }

        @Test
        fun `a group that wants hundreds of servers gets them in rounds`() {
            decide(group(scaling = scaling(min = 300, max = 400))) shouldContainExactly List(50) { Start(MIN_ONLINE) }
        }
    }

    @Nested
    inner class Rolling {
        @Test
        fun `a group whose servers a roll replaces is never drained, but still gets its minimum`() {
            // The roll starts the replacement before it stops the old server, so the group has one too many.
            val single = group(scaling = scaling(min = 1, max = 1, players = 10))
            val old = server(players = 0, id = id(1), startedAt = T0.minusSeconds(300))
            val replacement = server(players = 0, id = id(2), startedAt = T0.minusSeconds(5))
            val proxies = group(type = GroupType.PROXY, id = "proxy", scaling = scaling(min = 1, max = 2))
            val proxy = { n: Int -> server(groupType = GroupType.PROXY, group = "proxy", id = id(n)) }

            decide(single, old, replacement, rolling = true).shouldBeEmpty()
            decide(proxies, proxy(1), proxy(2), rolling = true).shouldBeEmpty()
            decide(group(scaling = scaling(min = 2)), rolling = true) shouldContainExactly List(2) { Start(MIN_ONLINE) }
        }

        @Test
        fun `a proxy the roll drains is not brought back, a new one starts instead (D-0300)`() {
            // At its maximum, counting the ones that leave: those take no slot, as the roll's own replacements do not.
            val proxies = group(type = GroupType.PROXY, id = "proxy", scaling = scaling(min = 2, max = 2, players = 10))
            val proxy = { n: Int, state: ServerState, players: Int ->
                server(state = state, groupType = GroupType.PROXY, group = "proxy", id = id(n), players = players)
            }
            val leaving = proxy(1, ServerState.DRAINING, 3)

            decide(proxies, leaving, proxy(2, ServerState.RUNNING, 1), rolling = true) shouldContainExactly
                listOf(Start(MIN_ONLINE))
            decide(
                proxies.copy(scaling = scaling(min = 1, max = 2, players = 10)),
                leaving,
                proxy(2, ServerState.RUNNING, 9),
                rolling = true,
            ) shouldContainExactly listOf(Start(LOAD))
            decide(proxies, leaving, proxy(2, ServerState.RUNNING, 9), proxy(3, ServerState.RUNNING, 9), rolling = true)
                .shouldBeEmpty()
        }
    }

    @Nested
    inner class Dynamic {
        private val lobby = group(scaling = scaling(min = 2, max = 4, players = 10))

        @Test
        fun `pending servers count toward minOnline`() {
            decide(lobby, server(state = ServerState.STARTING)) shouldContainExactly listOf(Start(MIN_ONLINE))
        }

        @Test
        fun `servers in a game are not lobby capacity`() {
            val ingame = server(gameState = GameState.INGAME, players = 8, id = id(1))
            decide(lobby, ingame) shouldContainExactly List(2) { Start(MIN_ONLINE) }
        }

        @Test
        fun `minOnline respects maxInstances`() {
            val full = group(scaling = scaling(min = 3, max = 3, players = 10))
            val ingame = (1..2).map { server(gameState = GameState.INGAME, id = id(it)) }.toTypedArray()

            decide(full, *ingame) shouldContainExactly listOf(Start(MIN_ONLINE))
        }

        @Test
        fun `load above the threshold starts one server`() {
            decide(lobby, server(players = 9, id = id(1)), server(players = 8, id = id(2))) shouldContainExactly
                listOf(Start(LOAD))
        }

        @Test
        fun `no scale-up beyond maxInstances`() {
            val busy = (1..4).map { server(players = 10, id = id(it)) }.toTypedArray()
            decide(lobby, *busy).shouldBeEmpty()
        }

        @Test
        fun `low load drains the youngest empty lobbies above minOnline`() {
            val old = server(players = 0, id = id(1), startedAt = T0.minusSeconds(300))
            val young = server(players = 0, id = id(2), startedAt = T0.minusSeconds(60))
            val busy = server(players = 1, id = id(3), startedAt = T0.minusSeconds(30))

            decide(lobby, old, young, busy) shouldContainExactly listOf(Drain(id(2), SCALE_DOWN))
        }

        @Test
        fun `servers with players are never drained for low load`() {
            val lobbies = (1..3).map { server(players = 1, id = id(it)) }.toTypedArray()
            decide(lobby, *lobbies).shouldBeEmpty()
        }

        @Test
        fun `scaling down keeps enough empty lobbies that none start right after (D-0324)`() {
            val busy = group(scaling = scaling(min = 1, max = 20, players = 50))
            val full = (1..2).map { server(players = 50, id = id(it)) }
            val empty = (3..10).map { server(id = id(it), startedAt = T0.plusSeconds(it.toLong())) }

            // 100 players on 4 lobbies are a load of 0.5, below the middle of 0.3 and 0.8; on 3 it would be 0.67.
            decide(busy, *(full + empty).toTypedArray()) shouldContainExactly
                (10 downTo 5).map { Drain(id(it), SCALE_DOWN) }
            decide(busy, *(full + empty.take(2)).toTypedArray()).shouldBeEmpty()
        }

        @Test
        fun `servers on their way count as room, so a slow start brings one server and not one per cooldown`() {
            val slow = group(scaling = scaling(min = 1, max = 10, players = 50))
            val busy = server(players = 45, id = id(1))
            val coming = server(state = ServerState.PREPARING, id = id(2))

            decide(slow, busy) shouldContainExactly listOf(Start(LOAD))
            decide(slow, busy, coming).shouldBeEmpty()
            // Eight full ones are more than the one on its way can relieve.
            val full = (3..10).map { server(players = 50, id = id(it)) }.toTypedArray()
            decide(slow, *full, coming) shouldContainExactly listOf(Start(LOAD))
        }
    }

    @Nested
    inner class Proxy {
        private val proxies =
            group(type = GroupType.PROXY, id = "proxy", scaling = scaling(min = 2, max = 4, players = 100))

        private fun proxy(
            n: Int,
            players: Int = 0,
            state: ServerState = ServerState.RUNNING,
        ) = server(state = state, groupType = GroupType.PROXY, group = "proxy", players = players, id = id(n))

        @Test
        fun `minOnline undrains draining proxies before starting new ones`() {
            val draining = scaledDown(2, players = 5)

            decide(proxies, draining) shouldContainExactly listOf(Undrain(id(2), MIN_ONLINE), Start(MIN_ONLINE))
        }

        @Test
        fun `minOnline starts nothing while enough draining proxies can come back`() {
            val tight = group(type = GroupType.PROXY, id = "proxy", scaling = scaling(min = 3, max = 3, players = 100))
            val draining = (1..2).map { scaledDown(it) }.toTypedArray()

            decide(tight, proxy(3), *draining) shouldContainExactly
                listOf(Undrain(id(1), MIN_ONLINE), Undrain(id(2), MIN_ONLINE))
        }

        @Test
        fun `high load undrains first, otherwise starts`() {
            decide(proxies, proxy(1, 90), proxy(2, 90), scaledDown(3)) shouldContainExactly
                listOf(Undrain(id(3), LOAD))
            decide(proxies, proxy(1, 90), proxy(2, 90)) shouldContainExactly listOf(Start(LOAD))
        }

        @Test
        fun `low load drains the quietest proxy above minOnline`() {
            decide(proxies, proxy(1, 10), proxy(2, 3), proxy(3, 20)) shouldContainExactly
                listOf(Drain(id(2), SCALE_DOWN))
            decide(proxies, proxy(1, 0), proxy(2, 0)).shouldBeEmpty()
        }

        @Test
        fun `a proxy somebody else stops never comes back, a new one starts in its place (D-0324)`() {
            val single =
                group(type = GroupType.PROXY, id = "proxy", scaling = scaling(min = 1, max = 1, players = 100))
            val stopped = proxy(1, players = 20, state = ServerState.DRAINING)

            decide(single, stopped) shouldContainExactly listOf(Start(MIN_ONLINE))
            decide(proxies, proxy(2, 90), proxy(3, 90), stopped) shouldContainExactly listOf(Start(LOAD))
        }

        @Test
        fun `low load keeps a proxy whose players would fill the others`() {
            val tight =
                group(
                    type = GroupType.PROXY,
                    id = "proxy",
                    scaling = scaling(min = 1, max = 4, players = 100, up = 0.5, down = 0.4),
                )

            decide(tight, proxy(1, 0), proxy(2, 75)).shouldBeEmpty()
            decide(tight, proxy(1, 0), proxy(2, 40)) shouldContainExactly listOf(Drain(id(1), SCALE_DOWN))
        }

        @Test
        fun `proxies on their way count as room`() {
            decide(proxies, proxy(1, 90), proxy(2, 90), proxy(3, state = ServerState.STARTING)).shouldBeEmpty()
        }

        private fun scaledDown(
            n: Int,
            players: Int = 0,
        ) = proxy(n, players, ServerState.DRAINING).copy(scaledDown = true)
    }

    @Nested
    inner class Static {
        private val smp = group(type = GroupType.STATIC, id = "smp", scaling = scaling(min = 1, max = 1))

        @Test
        fun `starts the one server when none is active, ignoring cooldown`() {
            decide(smp, lastScaledAt = T0) shouldContainExactly listOf(Start(STATIC))
            decide(
                smp,
                server(groupType = GroupType.STATIC, group = "smp", state = ServerState.STARTING),
            ).shouldBeEmpty()
        }

        @Test
        fun `minOnline zero keeps it off`() {
            val off = group(type = GroupType.STATIC, id = "smp", scaling = scaling(min = 0, max = 1))
            decide(off).shouldBeEmpty()
        }
    }
}
