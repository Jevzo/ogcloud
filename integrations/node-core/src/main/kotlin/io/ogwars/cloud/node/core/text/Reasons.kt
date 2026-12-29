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
        NodeErrors.OWN_PUNISHMENT -> text(Message.ERROR_OWN_PUNISHMENT)
        NodeErrors.UNKNOWN_REASON -> text(Message.ERROR_UNKNOWN_REASON)
        NodeErrors.OWN_REPORT -> text(Message.ERROR_OWN_REPORT)
        NodeErrors.NOT_SEEN_LATELY -> text(Message.ERROR_NOT_SEEN_LATELY)
        NodeErrors.ALREADY_REPORTED -> text(Message.ERROR_ALREADY_REPORTED)
        NodeErrors.UNKNOWN_CASE -> text(Message.ERROR_UNKNOWN_CASE)
        NodeErrors.CASE_TAKEN -> text(Message.ERROR_CASE_TAKEN)
        NodeErrors.CASE_NOT_YOURS -> text(Message.ERROR_CASE_NOT_YOURS)
        NodeErrors.NOT_MODERATOR -> text(Message.ERROR_NOT_MODERATOR)
        NodeErrors.UNAVAILABLE -> text(Message.ERROR_UNAVAILABLE)
        NodeErrors.INVALID, NodeErrors.NODE_TYPE -> text(Message.ERROR_INVALID)
        else -> RichText.plain(reason)
    }
