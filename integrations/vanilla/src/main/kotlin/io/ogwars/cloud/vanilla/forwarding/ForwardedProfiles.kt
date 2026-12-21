package io.ogwars.cloud.vanilla.forwarding

import io.ogwars.cloud.node.core.forwarding.ForwardedLogin
import com.google.gson.GsonBuilder
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.PropertyMap

/**
 * The profile a forwarded player logs in with: the proxy's UUID and properties (their skin) under the name they
 * asked for. Read through authlib's own serializer, as the mods shade a Guava of their own that Minecraft's
 * [PropertyMap] must not see.
 */
object ForwardedProfiles {
    private val gson = GsonBuilder().registerTypeAdapter(PropertyMap::class.java, PropertyMap.Serializer()).create()

    fun of(
        login: ForwardedLogin,
        name: String,
    ): GameProfile = GameProfile(login.uuid, name, gson.fromJson(login.propertiesJson, PropertyMap::class.java))
}
