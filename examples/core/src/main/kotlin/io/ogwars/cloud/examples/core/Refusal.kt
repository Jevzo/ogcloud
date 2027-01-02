package io.ogwars.cloud.examples.core

/** Why something a player asked for does not go. Every reason has its words in the proxy's texts. */
enum class Reason {
    UNKNOWN_PLAYER,
    OFFLINE,
    YOURSELF,
    ALREADY_FRIENDS,
    NOT_FRIENDS,
    ALREADY_ASKED,
    TOO_MANY_REQUESTS,
    NO_REQUEST,
    TAKES_NO_REQUESTS,
    TAKES_NO_JUMPS,
    SAME_SERVER,
    SERVER_FULL,
    YOUR_FRIENDS_FULL,
    THEIR_FRIENDS_FULL,
    NO_PARTY,
    NOT_PARTY_OWNER,
    NOT_IN_YOUR_PARTY,
    ALREADY_IN_PARTY,
    THEY_ARE_IN_YOUR_PARTY,
    PARTY_FULL,
    ALREADY_INVITED,
    NO_INVITATION,
    WRONG_CODE,
    KICKED_FROM_PARTY,
    PARTY_IS_PRIVATE,
    ANNOUNCED_ALREADY,
    NOT_ENOUGH_COINS,
    UNKNOWN_MODE,
}

/** Undoes the transaction it is thrown in; the player reads the [reason]. */
class Refusal(
    val reason: Reason,
) : RuntimeException(reason.name, null, false, false)

internal fun refuse(reason: Reason): Nothing = throw Refusal(reason)
