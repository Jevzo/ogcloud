package io.ogwars.cloud.domain.npc

import io.ogwars.cloud.domain.group.GroupId
import io.ogwars.cloud.domain.network.RoutingStrategy
import io.ogwars.cloud.domain.text.FieldText
import io.ogwars.cloud.domain.text.requireTexts
import io.ogwars.cloud.text.SkinLimits
import io.ogwars.cloud.text.TextField
import java.util.UUID

data class Location(
    val world: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
) {
    fun requireValid() {
        require(world.isNotBlank() && world.none(Char::isISOControl)) { "The location names no world" }
        // JSON writes neither infinity nor NaN as a number, so the API could not give such a place back.
        require(listOf(x, y, z).all(Double::isFinite) && yaw.isFinite() && pitch.isFinite()) {
            "The location's coordinates must be numbers"
        }
    }
}

data class NpcSkin(
    val texture: String,
    val signature: String,
)

sealed interface NpcAction {
    /** Sends the clicking player to [groupId]; null routing uses the network default. */
    data class Transfer(
        val groupId: GroupId,
        val routingStrategy: RoutingStrategy?,
    ) : NpcAction
}

/** A managed NPC, shown on every server of [groupId]. */
data class Npc(
    val id: UUID,
    val groupId: GroupId,
    val location: Location,
    val title: String = "",
    val subtitle: String = "",
    val skin: NpcSkin? = null,
    val lookAtPlayers: Boolean = true,
    val leftClick: NpcAction? = null,
    val rightClick: NpcAction? = null,
) {
    /** Refuses what players could not be shown, before the NPC is saved: its place, texts (D-0205) and skin. */
    fun requireValid() {
        location.requireValid()
        requireTexts(
            FieldText("title", TextField.NPC_TITLE, title),
            FieldText("subtitle", TextField.NPC_SUBTITLE, subtitle),
        )
        skin?.let { SkinLimits.require("Skin", it.texture, it.signature) }
    }
}
