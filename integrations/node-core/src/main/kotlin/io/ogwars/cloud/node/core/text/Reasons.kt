package io.ogwars.cloud.node.core.text

import io.ogwars.cloud.contracts.NodeErrors
import io.ogwars.cloud.text.RichText

/** The catalog text for a reason the gateway or the API gave (D-0068, D-0132, D-0364); an unknown reason is shown as it came. */
fun Messages.reason(reason: String): RichText =
    when (reason) {
        NodeErrors.NOT_PERMITTED -> text(Message.ERROR_NOT_PERMITTED)
        NodeErrors.PLAYER_ELSEWHERE -> text(Message.ERROR_PLAYER_ELSEWHERE)
        NodeErrors.UNKNOWN_GROUP -> text(Message.ERROR_UNKNOWN_GROUP)
        NodeErrors.UNKNOWN_PERMISSION_GROUP -> text(Message.ERROR_UNKNOWN_PERMISSION_GROUP)
        NodeErrors.GROUP_FULL -> text(Message.ERROR_GROUP_FULL)
        NodeErrors.RATE_LIMITED -> text(Message.ERROR_RATE_LIMITED)
        NodeErrors.NOT_OWN_SERVER -> text(Message.ERROR_NOT_OWN_SERVER)
        NodeErrors.UNKNOWN_PLAYER -> text(Message.ERROR_UNKNOWN_PLAYER)
        NodeErrors.PLAYER_OFFLINE -> text(Message.ERROR_PLAYER_OFFLINE)
        NodeErrors.PLAYER_PROTECTED -> text(Message.ERROR_PLAYER_PROTECTED)
        NodeErrors.UNKNOWN_PUNISHMENT -> text(Message.ERROR_UNKNOWN_PUNISHMENT)
        NodeErrors.ALREADY_PUNISHED -> text(Message.ERROR_ALREADY_PUNISHED)
        NodeErrors.NOTHING_TO_LIFT -> text(Message.ERROR_NOTHING_TO_LIFT)
        NodeErrors.UNAVAILABLE -> text(Message.ERROR_UNAVAILABLE)
        NodeErrors.INVALID, NodeErrors.NODE_TYPE -> text(Message.ERROR_INVALID)
        else -> RichText.plain(reason)
    }
