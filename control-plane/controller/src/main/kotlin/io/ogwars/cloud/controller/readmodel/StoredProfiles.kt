package io.ogwars.cloud.controller.readmodel

import io.ogwars.cloud.contracts.node.v1.PlayerProfile
import io.ogwars.cloud.domain.store.ReadModelKind
import io.ogwars.cloud.domain.store.ReadModelStore
import com.google.protobuf.InvalidProtocolBufferException

private const val MAX_ATTEMPTS = 10

/** Stores [profile] unless a newer one is there, since changes of one rank may cross; returns the one that stands. */
internal fun ReadModelStore.writeProfile(profile: PlayerProfile): PlayerProfile {
    repeat(MAX_ATTEMPTS) {
        val stored = get(ReadModelKind.PLAYER_PROFILE, profile.playerUuid)
        val newer = stored?.let(::parsed)?.takeIf { it.version > profile.version }
        if (newer != null) return newer
        if (replace(ReadModelKind.PLAYER_PROFILE, profile.playerUuid, stored, profile.toByteArray())) return profile
    }
    throw IllegalStateException("The profile of ${profile.playerUuid} kept changing")
}

private fun parsed(stored: ByteArray): PlayerProfile? =
    try {
        PlayerProfile.parseFrom(stored)
    } catch (_: InvalidProtocolBufferException) {
        // Nobody can read it, so it is replaced like an older one.
        null
    }
