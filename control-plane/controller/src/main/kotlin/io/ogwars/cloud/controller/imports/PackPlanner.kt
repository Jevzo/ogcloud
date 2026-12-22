package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.imports.PackIndex.Companion.printable
import io.ogwars.cloud.controller.runtime.BundlePlan
import io.ogwars.cloud.domain.runtime.Platform
import io.ogwars.cloud.domain.runtime.RuntimePlugin
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import org.springframework.stereotype.Component
import java.net.URI
import java.util.TreeMap

/** Where one file of the template comes from. */
sealed interface PackSource {
    data class Download(
        val url: URI,
        val sha1: String,
        val sha512: String,
    ) : PackSource

    /** An entry of the pack's own zip. */
    data class Entry(
        val name: String,
    ) : PackSource
}

/** A file in the pack's zip. */
data class PackEntry(
    val name: String,
    val sizeBytes: Long,
)

/** Every file of the template by its path, in order, and what the operator should know. */
data class PackPlan(
    val files: Map<String, PackSource>,
    val warnings: List<String>,
)

/**
 * Decides what a pack becomes before anything is downloaded: it must fit the group's profile (D-0263), and what the
 * runtime bundle already ships stays out (D-0275). `overrides/` replaces the pack's files, `server-overrides/` both.
 */
@Component
class PackPlanner(
    private val bundles: BundlePlan,
    private val properties: ImportProperties,
) {
    fun plan(
        index: PackIndex,
        entries: List<PackEntry>,
        profile: RuntimeProfile,
    ): PackPlan {
        val warnings = compatibility(index, profile).toMutableList()
        val files = TreeMap<String, PackSource>()
        var bytes = 0L
        index.files.filter(PackFile::onServers).forEach { file ->
            val path = serverPath(file.path)
            val shipped = shippedAs(file, profile)
            if (shipped == null) {
                files[path] = PackSource.Download(allowed(file), file.sha1, file.sha512)
                bytes += file.sizeBytes
            } else {
                warnings += "left out $path, since OgCloud ships ${shipped.id} ${shipped.version}"
            }
        }
        OVERRIDES.forEach { directory ->
            entries.filter { it.name.startsWith(directory) }.forEach { entry ->
                files[serverPath(entry.name.removePrefix(directory))] = PackSource.Entry(entry.name)
                bytes += entry.sizeBytes
            }
        }
        bundles.sourcesFor(profile).map { it.path }.filter { files.remove(it) != null }.forEach {
            warnings += "left out $it, since OgCloud writes that file"
        }
        check(files, bytes)
        return PackPlan(files, warnings)
    }

    private fun compatibility(
        index: PackIndex,
        profile: RuntimeProfile,
    ): List<String> {
        val minecraft = index.dependencies[MINECRAFT] ?: refuse("The pack names no Minecraft version")
        val loaders = index.dependencies.filterKeys(LOADERS::containsKey)
        val (loader, version) = loaders.entries.singleOrNull() ?: refuse("The pack must name one mod loader")
        if (LOADERS[loader] != profile.platform) {
            refuse("The pack needs ${printable("$loader $version")}, and the group runs ${profile.id}")
        }
        if (minecraft != profile.version) {
            refuse("The pack is for Minecraft ${printable(minecraft)}, and the group runs ${profile.id}")
        }
        val unknown = index.dependencies.keys - LOADERS.keys - MINECRAFT
        return listOfNotNull(
            "the pack asks for ${printable("$loader $version")}, the server runs ${profile.loader}"
                .takeIf { version != profile.loader },
        ) + unknown.map { "the pack also needs ${printable(it)}, which OgCloud does not know" }
    }

    /** The bundle's mod from the same Modrinth project; two copies of a mod stop the server from starting. */
    private fun shippedAs(
        file: PackFile,
        profile: RuntimeProfile,
    ): RuntimePlugin? {
        val projects = file.downloads.mapNotNull(::modrinthProject)
        return profile.plugins.find { modrinthProject(URI(it.url)) in projects }
    }

    private fun modrinthProject(url: URI): String? =
        MODRINTH_FILE
            .find(url.toString())
            ?.groupValues
            ?.get(1)

    private fun allowed(file: PackFile): URI =
        file.downloads.find(properties::allows)
            ?: refuse(
                "${printable(file.path)} can only be downloaded from " +
                    file.downloads
                        .map { printable(it.host.orEmpty()) }
                        .ifEmpty { listOf("nowhere") }
                        .joinToString() +
                    ", which packs may not use",
            )

    /** The path below the server's directory. Refuses what the template loader would, before a server meets it. */
    private fun serverPath(raw: String): String {
        val segments = raw.split('/').filterNot { it == "." || it.isEmpty() }
        val unsafe =
            raw.startsWith('/') || '\\' in raw || DRIVE.containsMatchIn(raw) || raw.any(Char::isISOControl) ||
                ".." in segments || segments.isEmpty() || segments.first().startsWith(STATE_DIRECTORY)
        if (unsafe) refuse("The pack writes to '${printable(raw)}', which is not a path below the server")
        // A longer name would stop every server that starts from the template.
        if (raw.length > MAX_PATH || segments.any { it.toByteArray().size > MAX_NAME_BYTES }) {
            refuse("The pack's path '${printable(raw)}' is too long")
        }
        return segments.joinToString("/")
    }

    private fun check(
        files: Map<String, PackSource>,
        bytes: Long,
    ) {
        if (files.isEmpty()) refuse("The pack holds no files for a server")
        if (files.size > properties.maxFiles) {
            refuse("The pack has ${files.size} files; at most ${properties.maxFiles} are imported")
        }
        if (bytes > properties.maxSize.toBytes()) refuse(tooLarge())
        files.keys.forEach { path ->
            val parent = parents(path).find(files::containsKey) ?: return@forEach
            refuse("The pack uses ${printable(parent)} as a file and as a directory")
        }
    }

    private fun parents(path: String): Sequence<String> =
        generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }
            .takeWhile(String::isNotEmpty)

    fun tooLarge() = "The pack unpacks to more than ${properties.maxSize.toMegabytes()} MB"

    private fun refuse(reason: String): Nothing = throw PackRefusedException(reason)

    private companion object {
        const val MINECRAFT = "minecraft"

        /** The loaders a pack can name; null for those OgCloud does not run (D-0031). */
        val LOADERS =
            mapOf(
                "fabric-loader" to Platform.FABRIC,
                "neoforge" to Platform.NEOFORGE,
                "forge" to null,
                "quilt-loader" to null,
            )

        /** In the order they apply; `client-overrides/` is not for servers. */
        val OVERRIDES = listOf("overrides/", "server-overrides/")

        const val MAX_PATH = 1024

        /** What Linux file systems take for one name. */
        const val MAX_NAME_BYTES = 255

        /** What the template loader keeps in the server's directory for itself. */
        const val STATE_DIRECTORY = ".ogcloud"
        val DRIVE = Regex("^[A-Za-z]:")
        val MODRINTH_FILE = Regex("^https://cdn\\.modrinth\\.com/data/([^/]+)/")
    }
}
