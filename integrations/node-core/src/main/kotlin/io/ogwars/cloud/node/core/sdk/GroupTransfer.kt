package io.ogwars.cloud.node.core.sdk

import io.ogwars.cloud.contracts.events.v1.RoutingStrategy
import io.ogwars.cloud.node.core.runtime.ServerRuntime
import java.util.UUID

/** Moves a player into a group, as the SDK's transfers do; an unset strategy, or an unknown one, leaves the choice to the network. */
fun interface GroupTransfer {
    fun transfer(
        player: UUID,
        groupId: String,
        strategy: RoutingStrategy,
    )

    companion object {
        /** Through the SDK of the backend that [runtime] names, once it runs. */
        fun through(runtime: () -> ServerRuntime) =
            GroupTransfer { player, group, strategy ->
                runtime().api.transferPlayerToGroup(player, group, strategy.toSdk())
            }
    }
}
