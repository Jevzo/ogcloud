package io.ogwars.cloud.npc

import io.ogwars.cloud.node.core.world.Position
import java.util.UUID

/** A signed skin texture, as Mojang's session servers return it. */
data class NpcSkin(
    val texture: String,
    val signature: String,
)

/** A player who may see NPCs: where they stand and the [connection] the platform's [NpcPackets] send to. */
data class NpcViewer<C>(
    val uuid: UUID,
    val location: Position,
    val connection: C,
)

/** What an NPC shows and what a click does; [title] and [subtitle] are tag texts (D-0200), blank lines are left out. */
data class NpcSpec(
    val id: String,
    val location: Position,
    val title: String,
    val subtitle: String,
    val skin: NpcSkin?,
    val lookAtPlayers: Boolean,
    val onClick: (player: UUID, rightClick: Boolean) -> Unit,
    /** The group whose live counts fill `{players}` and `{servers}` in the text, if any. */
    val countsOf: String? = null,
)
