package io.ogwars.cloud.node.core.visibility

import java.util.UUID

/**
 * What a proxy tells a server with a hidden moderator's login (D-0363), as properties beside the token that vouches for
 * them (D-0065). Their profile says so too, but a server loads that only once they are in.
 */
data class HiddenLogin(
    /** The version of the profile that hid them. */
    val since: Long,
    /** Whom they come to stand beside. */
    val beside: UUID? = null,
) {
    fun toProperties(): Map<String, String> =
        listOfNotNull(SINCE to since.toString(), beside?.let { BESIDE to it.toString() }).toMap()

    companion object {
        private const val SINCE = "ogcloud-hidden"
        private const val BESIDE = "ogcloud-beside"

        /** The names of the properties, which nobody else gets to read. */
        val PROPERTIES: Set<String> = setOf(SINCE, BESIDE)

        /** Null for a player who does not hide. One whose version cannot be read hides until their profile is here. */
        fun of(properties: Map<String, String?>): HiddenLogin? {
            val since = properties[SINCE] ?: return null
            val beside = properties[BESIDE]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            return HiddenLogin(since.toLongOrNull() ?: 0, beside)
        }
    }
}
