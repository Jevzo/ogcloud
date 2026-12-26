package io.ogwars.cloud.text

/** What a Minecraft client reads of an NPC's skin; one longer value in its packet ends the player's connection. */
object SkinLimits {
    const val TEXTURE = 32_767
    const val SIGNATURE = 1_024

    /** Refuses a skin with an IllegalArgumentException naming [label] and the value that is too long. */
    fun require(
        label: String,
        texture: String,
        signature: String,
    ) {
        require(texture.length <= TEXTURE) { "$label texture: at most $TEXTURE characters, not ${texture.length}" }
        require(signature.length <= SIGNATURE) {
            "$label signature: at most $SIGNATURE characters, not ${signature.length}"
        }
    }
}
