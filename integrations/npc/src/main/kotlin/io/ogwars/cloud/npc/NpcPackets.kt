package io.ogwars.cloud.npc

import io.ogwars.cloud.text.RichText
import java.util.UUID

/** An NPC as players see it: a fake player plus one floating name per text line. */
class ShownNpc(
    val spec: NpcSpec,
    val bodyId: Int,
    /** The fake player's profile; its name stays hidden through [NpcPackets.TEAM]. */
    val profileId: UUID,
    val profileName: String,
    /** Entity ids of its non-blank text lines, top first. */
    val lineIds: List<Int>,
)

/**
 * The packets that show NPCs to a viewer's connection [C]. Paper and PandaSpigot send them through PacketEvents,
 * whose player and entity packets differ between 1.8 and the current line; Fabric and NeoForge through Minecraft's
 * own classes (D-0267). The platform picks one.
 */
interface NpcPackets<C> {
    /** Once per viewer, before their first NPC: the team that hides NPC name tags. */
    fun prepare(connection: C)

    fun spawn(
        connection: C,
        npc: ShownNpc,
        lines: List<RichText>,
    )

    fun rename(
        connection: C,
        lineId: Int,
        text: RichText,
    )

    fun look(
        connection: C,
        npc: ShownNpc,
        yaw: Float,
        pitch: Float,
    )

    fun despawn(
        connection: C,
        npc: ShownNpc,
    )

    /** 1.8 needs the fake player in the tab list while its skin loads; current clients never list it. */
    fun unlist(
        connection: C,
        npc: ShownNpc,
    ) = Unit

    companion object {
        const val TEAM = "ogcloud-npcs"

        /** Height above the NPC's feet of each line's armor stand, title first, so names float over its head. */
        val LINE_HEIGHTS = listOf(0.35, 0.1)

        /** The skin's profile property, as Mojang's session servers sign it. */
        const val TEXTURES = "textures"
    }
}
