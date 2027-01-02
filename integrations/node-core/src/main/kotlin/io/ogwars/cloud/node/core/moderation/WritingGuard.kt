package io.ogwars.cloud.node.core.moderation

import io.ogwars.cloud.contracts.PermissionNodes
import io.ogwars.cloud.node.core.permission.PermissionCache
import io.ogwars.cloud.node.core.state.NetworkState
import io.ogwars.cloud.text.RichText
import java.util.UUID

/**
 * What stands in the way of what players write on this node: a mute (D-0364), or a chat rule (D-0366). It answers with
 * what the writer reads instead, or null when nothing does. Safe on any thread.
 */
class WritingGuard(
    private val mutes: MuteGuard,
    private val rules: ChatRules,
    private val permissions: PermissionCache,
    private val network: NetworkState,
) {
    /** The same words to somebody else, as [to] tells them apart, are no repetition. */
    fun said(
        player: UUID,
        text: String,
        to: String = "",
    ): RichText? = mutes.refusal(player) ?: rulesFor(player)?.said(player, text, to)

    /** A command, with or without its slash; only those for talking are held back. */
    fun ran(
        player: UUID,
        command: String,
    ): RichText? {
        mutes.refusal(player, command)?.let { return it }
        val typed = TypedCommand(command)
        val spoken = typed.spoken
        return when {
            spoken is Spoken.To -> rulesFor(player)?.said(player, spoken.text, spoken.recipient.lowercase())
            spoken is Spoken.Answer -> rulesFor(player)?.said(player, spoken.text, to = null)
            spoken != null -> rulesFor(player)?.said(player, spoken.text)
            typed.isListedIn(network) -> rulesFor(player)?.said(player, typed.arguments)
            else -> null
        }
    }

    /** On a sign, in a book or on an item, each of [parts] by itself. */
    fun wrote(
        player: UUID,
        parts: List<String>,
    ): RichText? = mutes.refusal(player) ?: rulesFor(player)?.wrote(player, parts)

    private fun rulesFor(player: UUID): ChatRules? =
        rules.takeUnless { permissions.rank(player)?.grants(PermissionNodes.MOD_FILTER_BYPASS) == true }
}
