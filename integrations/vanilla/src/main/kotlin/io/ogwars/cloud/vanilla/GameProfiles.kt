package io.ogwars.cloud.vanilla

import io.ogwars.cloud.node.core.forwarding.ForwardedLogin
import io.ogwars.cloud.npc.NpcPackets
import io.ogwars.cloud.npc.NpcSkin
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.PropertyMap
import java.util.UUID

/**
 * Profiles OgCloud hands to Minecraft. Their properties go through authlib's own serializer, as the mods shade a Guava
 * of their own that Minecraft's [PropertyMap] must not see.
 */
object GameProfiles {
    private val gson = GsonBuilder().registerTypeAdapter(PropertyMap::class.java, PropertyMap.Serializer()).create()

    /** A forwarded player: the proxy's UUID and properties (their skin) under the name they asked for. */
    fun forwarded(
        login: ForwardedLogin,
        name: String,
    ): GameProfile = of(login.uuid, name, login.propertiesJson)

    /** An NPC's fake player, with its signed skin if it has one. */
    fun npc(
        id: UUID,
        name: String,
        skin: NpcSkin?,
    ): GameProfile {
        val properties = JsonArray()
        skin?.let {
            properties.add(
                JsonObject().apply {
                    addProperty("name", NpcPackets.TEXTURES)
                    addProperty("value", it.texture)
                    addProperty("signature", it.signature)
                },
            )
        }
        return of(id, name, properties.toString())
    }

    private fun of(
        id: UUID,
        name: String,
        propertiesJson: String,
    ) = GameProfile(id, name, gson.fromJson(propertiesJson, PropertyMap::class.java))
}
