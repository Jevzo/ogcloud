package io.ogwars.cloud.domain.runtime

enum class ProfileRole {
    BACKEND,
    PROXY,
}

/**
 * One runnable server platform version from contracts/runtime-profiles.yaml (D-0006); its [Platform] is generated
 * from the same file. [protocol] is the backend's native Minecraft protocol number, 0 for proxies; [loader] is the mod
 * loader's version the image runs, for platforms that have one.
 */
data class RuntimeProfile(
    val id: String,
    val platform: Platform,
    val version: String,
    val protocol: Int,
    val javaVersion: Int,
    val loader: String? = null,
) {
    val role: ProfileRole get() = platform.role

    /** What people read: the server software and the version it runs, e.g. "Paper 26.3". */
    val displayName: String get() = "${platform.displayName} $version"

    /** The third-party plugins in this profile's runtime bundle. */
    val plugins: List<RuntimePlugin> get() = RuntimeProfiles.PLUGINS.filter { platform in it.platforms }

    /** The smallest memory limit a group of this platform may set, if the catalog names one (D-0177). */
    val minimumMemoryBytes: Long? get() = RuntimeProfiles.MINIMUM_MEMORY_BYTES[platform]

    companion object {
        fun find(id: String): RuntimeProfile? = RuntimeProfiles.ALL.find { it.id == id }

        /** The profile's [displayName], or the id itself when this release no longer has the profile. */
        fun displayNameOf(id: String): String = find(id)?.displayName ?: id
    }
}
