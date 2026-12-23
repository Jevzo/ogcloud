package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.imports.PackIndex.Companion.printable
import io.ogwars.cloud.controller.runtime.BundlePlan
import io.ogwars.cloud.domain.runtime.Platform
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import org.springframework.stereotype.Component
import java.util.TreeMap

/** What a pack says it was made for; null where it does not say. [loader] is one of [PackRules.LOADERS] or unknown. */
data class PackNeeds(
    val minecraft: String?,
    val loader: String?,
    val loaderVersion: String?,
)

/** What holds for every pack, whatever its format: where it may write, what it may be made for and how large it is. */
@Component
class PackRules(
    private val bundles: BundlePlan,
    private val properties: ImportProperties,
) {
    /** Refuses a pack made for another loader or Minecraft version (D-0263); returns what else to say about it. */
    fun compatibility(
        needs: PackNeeds,
        profile: RuntimeProfile,
    ): List<String> {
        if (needs.loader != null && LOADERS[needs.loader] != profile.platform) {
            val wanted = printable("${needs.loader} ${needs.loaderVersion.orEmpty()}".trim())
            refuse("The pack needs $wanted, and the group runs ${profile.id}")
        }
        if (needs.minecraft != null && needs.minecraft != profile.version) {
            refuse("The pack is for Minecraft ${printable(needs.minecraft)}, and the group runs ${profile.id}")
        }
        val unsaid =
            listOfNotNull(
                "Minecraft version".takeIf { needs.minecraft == null },
                "mod loader".takeIf { needs.loader == null },
            )
        return listOfNotNull(
            "the pack does not name its ${unsaid.joinToString(" or ")}, so the group's ${profile.id} is assumed"
                .takeIf { unsaid.isNotEmpty() },
            "the pack asks for ${printable(
                "${needs.loader} ${needs.loaderVersion}",
            )}, the server runs ${profile.loader}"
                .takeIf { needs.loaderVersion != null && needs.loaderVersion != profile.loader },
        )
    }

    /** The path below the server's directory. Refuses what the template loader would, before a server meets it. */
    fun serverPath(raw: String): String {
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

    /**
     * The finished plan of [files], keyed by [serverPath], with [bytes] as the pack announces them. A mod the runtime
     * bundle ships too stays: the loader runs the newer copy (D-0279). Only the bundle's own paths are taken out.
     */
    fun finish(
        name: String,
        files: Map<String, PackSource>,
        bytes: Long,
        warnings: List<String>,
        profile: RuntimeProfile,
    ): PackPlan {
        val sorted = TreeMap(files)
        val replaced = bundles.sourcesFor(profile).map { it.path }.filter { sorted.remove(it) != null }
        // A stranger's operators would be operators here (D-0280).
        val playerLists = sorted.keys.removeIf(PLAYER_LIST::matches)
        check(sorted, bytes)
        return PackPlan(
            name,
            sorted,
            warnings +
                listOfNotNull("left out the pack's operators, whitelist or bans".takeIf { playerLists }) +
                replaced.map { "left out $it, since OgCloud writes that file" },
        )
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

    companion object {
        const val FABRIC = "fabric-loader"
        const val NEOFORGE = "neoforge"
        const val FORGE = "forge"
        const val QUILT = "quilt-loader"

        /** The loaders a pack can name, as Modrinth writes them; null for those OgCloud does not run (D-0031). */
        val LOADERS = mapOf(FABRIC to Platform.FABRIC, NEOFORGE to Platform.NEOFORGE, FORGE to null, QUILT to null)

        /** Minecraft's lists of players in the server's directory, those of old versions included, which it converts. */
        private val PLAYER_LIST =
            Regex(
                """(ops|whitelist|white-list|banned-players|banned-ips|usercache|usernamecache)\.(json|txt)""",
                RegexOption.IGNORE_CASE,
            )

        private const val MAX_PATH = 1024

        /** What Linux file systems take for one name. */
        private const val MAX_NAME_BYTES = 255

        /** What the template loader keeps in the server's directory for itself. */
        private const val STATE_DIRECTORY = ".ogcloud"
        private val DRIVE = Regex("^[A-Za-z]:")
    }
}
