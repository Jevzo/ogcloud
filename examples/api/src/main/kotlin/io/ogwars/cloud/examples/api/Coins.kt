package io.ogwars.cloud.examples.api

import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Coins that players earn in every game. They fail for somebody who never was on the network. */
interface Coins {
    fun balance(player: UUID): CompletableFuture<Long>

    /** Gives [amount], more than 0, and completes with the new balance. */
    fun give(
        player: UUID,
        amount: Long,
    ): CompletableFuture<Long>

    /** Takes [amount], more than 0, or nothing at all and completes with false when the player has less. */
    fun take(
        player: UUID,
        amount: Long,
    ): CompletableFuture<Boolean>
}
