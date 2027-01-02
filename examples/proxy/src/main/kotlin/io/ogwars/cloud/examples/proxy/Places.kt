package io.ogwars.cloud.examples.proxy

import io.ogwars.cloud.examples.core.party.Place
import io.ogwars.cloud.sdk.OgCloudProxy
import io.ogwars.cloud.sdk.ServerState
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture

/** The network's running servers, asked for every other second at most, since OgCloud limits how often a proxy may. */
internal class Places(
    private val ogcloud: OgCloudProxy,
    private val clock: Clock,
) {
    private var asked = Instant.MIN
    private var answer = CompletableFuture<List<Place>>()

    @Synchronized
    fun all(): CompletableFuture<List<Place>> {
        val now = clock.instant()
        if (asked < now - FRESH || answer.isCompletedExceptionally) {
            asked = now
            answer =
                ogcloud.servers().thenApply { servers ->
                    servers.filter { it.state == ServerState.RUNNING }.map {
                        Place(it.serverId, it.displayName, it.groupId, it.players, it.maxPlayers, it.gameState)
                    }
                }
        }
        return answer
    }

    fun names(): CompletableFuture<Map<String, String>> =
        all().handle { places, _ -> places.orEmpty().associate { it.serverId to it.name } }

    private companion object {
        val FRESH: Duration = Duration.ofSeconds(2)
    }
}
