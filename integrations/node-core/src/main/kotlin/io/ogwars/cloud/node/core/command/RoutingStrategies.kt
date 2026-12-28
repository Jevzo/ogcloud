package io.ogwars.cloud.node.core.command

import io.ogwars.cloud.contracts.events.v1.RoutingStrategy
import java.util.Locale

private const val PREFIX = "ROUTING_STRATEGY_"

/** The strategy an admin typed, like `least_filled`; null for one that does not exist. */
fun routingStrategy(typed: String): RoutingStrategy? =
    RoutingStrategy.entries.firstOrNull { it.name == PREFIX + typed.uppercase(Locale.ROOT) }

/** The strategy as admins type it. */
fun RoutingStrategy.typed(): String = name.removePrefix(PREFIX).lowercase(Locale.ROOT)
