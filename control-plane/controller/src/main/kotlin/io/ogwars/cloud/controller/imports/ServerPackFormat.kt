package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.ogwars.cloud.domain.template.TemplateObjects
import org.springframework.stereotype.Component

/**
 * A server pack as CurseForge offers them (D-0265): a server's directory in a zip, without any fixed format. The template
 * keeps the world, the settings, the mods and whatever else the pack brings, but not what OgCloud's image provides
 * (D-0280).
 */
@Component
class ServerPackFormat(
    private val rules: PackRules,
) : PackFormat {
    override val id = JobKinds.SERVER_PACK

    override fun plan(
        pack: PackContent,
        profile: RuntimeProfile,
    ): PackPlan {
        val files = serverFiles(pack.entries)
        val texts = Texts(pack, files)
        refuseOtherPacks(files.keys, texts)
        // Only what is kept must be a good path; a log with a strange name is no reason to refuse a pack.
        val kept = files.filterKeys { !leftOut(it) }.mapKeys { (path, _) -> rules.serverPath(path) }
        val downloadsMods = downloadsMods(files.keys, texts)
        if (kept.keys.none(MOD::matches)) {
            refuse(
                "The server pack holds no mods" +
                    if (downloadsMods) ": its start script downloads them, which OgCloud does not run" else "",
            )
        }
        val warnings =
            rules.compatibility(ServerPackNeeds(files.keys, texts::of).read(), profile) +
                listOfNotNull(
                    "the pack's start script may download more mods, which OgCloud does not run".takeIf {
                        downloadsMods
                    },
                    "left out the pack's JVM arguments; the group has its own".takeIf { setsJvmArguments(texts) },
                )
        return rules.finish(
            NAME,
            kept.mapValues { (_, entry) -> PackSource.Entry(entry.name) },
            kept.values.sumOf { it.sizeBytes },
            warnings,
            profile,
        )
    }

    /** Text files of the pack by their path below the server's directory. */
    private class Texts(
        private val pack: PackContent,
        private val files: Map<String, PackEntry>,
    ) {
        fun of(path: String): String? = files[path]?.let { pack.read(it.name) }?.decodeToString()?.removePrefix(MARK)

        private companion object {
            /** What Windows editors put in front of a text. */
            const val MARK = "\uFEFF"
        }
    }

    /**
     * The pack's files by their path below the server's directory, which is where its `mods` folder is: many packs put
     * everything into a folder of their own, some with a readme beside it. Old Windows tools write backslashes.
     */
    private fun serverFiles(entries: List<PackEntry>): Map<String, PackEntry> {
        val files =
            entries
                .map { it.name.replace('\\', '/') to it }
                .filterNot { (name, _) -> name.endsWith('/') || JUNK.containsMatchIn(name) }
                .associate { (name, entry) -> tidy(name) to entry }
        val folder = serverFolder(files.keys)
        return files.filterKeys { it.startsWith(folder) }.mapKeys { (path, _) -> path.removePrefix(folder) }
    }

    /** One spelling for each path. A path that starts at the root keeps its slash and is refused for it later. */
    private fun tidy(name: String): String {
        val path = name.split('/').filterNot { it == "." || it.isEmpty() }.joinToString("/")
        return if (name.startsWith('/')) "/$path" else path
    }

    /** With its slash at the end; empty when the server's files are at the top of the pack. */
    private fun serverFolder(paths: Set<String>): String {
        val withMods =
            paths
                .mapNotNull(::folderOfMod)
                // Of a pack for players or for Modrinth, which is recognised at its top.
                .map { it.replace(OVERRIDES, "$1") }
                .distinct()
        val highest = withMods.minOfOrNull { folder -> folder.count { it == '/' } } ?: return onlyFolder(paths)
        return withMods.filter { folder -> folder.count { it == '/' } == highest }.singleOrNull()
            ?: refuse("The zip holds more than one server; upload one server pack")
    }

    /** What stands before `mods/<name>.jar`; no regular expression, which thousands of folders in a name would break. */
    private fun folderOfMod(path: String): String? {
        val folder = path.substringBeforeLast('/', "")
        val isMod = !path.startsWith('/') && path.endsWith(".jar") && folder.substringAfterLast('/') == "mods"
        return if (isMod) folder.removeSuffix("mods") else null
    }

    /** Without mods anywhere, the folder everything is in, so the refusal can say what the pack is. */
    private fun onlyFolder(paths: Set<String>): String =
        paths
            .map { it.substringBefore('/', "") }
            .distinct()
            .singleOrNull()
            ?.takeIf { it.isNotEmpty() && it.lowercase() !in SERVER_FOLDERS }
            ?.let { "$it/" }
            .orEmpty()

    private fun refuseOtherPacks(
        paths: Set<String>,
        texts: Texts,
    ) {
        if (PackIndex.FILE_NAME in paths) refuse("This is a Modrinth pack; import it as a .mrpack")
        val forPlayers = texts.of("manifest.json")?.contains("minecraftModpack") == true
        if (forPlayers && paths.any { it.startsWith("overrides/") }) {
            refuse("This is the pack for players; download its server pack from CurseForge")
        }
    }

    private fun leftOut(path: String): Boolean =
        if ('/' in path) path.substringBefore('/').lowercase() in PROVIDED_FOLDERS else PROVIDED_FILE.matches(path)

    /** Whether the pack fetches mods when it starts: through ServerStarter's settings or packwiz's installer. */
    private fun downloadsMods(
        paths: Set<String>,
        texts: Texts,
    ): Boolean =
        texts.of(ServerPackNeeds.SETUP_CONFIG)?.let { ServerPackNeeds.yamlValue(it, "modpackUrl") } != null ||
            paths.any { it.startsWith("packwiz-installer") } ||
            ServerPackNeeds.START_SCRIPTS.any { texts.of(it)?.contains("packwiz-installer") == true }

    private fun setsJvmArguments(texts: Texts): Boolean =
        texts
            .of("user_jvm_args.txt")
            ?.lines()
            .orEmpty()
            .any { it.isNotBlank() && !it.trimStart().startsWith("#") }

    private fun refuse(reason: String): Nothing = throw PackRefusedException(reason)

    private companion object {
        const val NAME = "Server pack"
        val MOD = Regex("""mods/.+\.jar""")
        val OVERRIDES = Regex("""(^|/)(?:client-|server-)?overrides/$""")
        val JUNK = Regex("""(^|/)(__MACOSX/|\.DS_Store$|Thumbs\.db$|desktop\.ini$)""")

        /** What the server image provides, or a run of the pack left behind. */
        val PROVIDED_FOLDERS = TemplateObjects.CHURN_DIRECTORIES.toSet() + ".mixin.out"

        /** Folders that belong to a server, so a pack that holds only one of them is not wrapped in it. */
        val SERVER_FOLDERS =
            PROVIDED_FOLDERS + setOf("mods", "config", "defaultconfigs", "kubejs", "datapacks", "world")

        /** In the server's directory itself: server jars, start scripts and the files that describe the pack. */
        val PROVIDED_FILE =
            Regex(
                """.+\.(jar|jar\.log|sh|bat|cmd|ps1|command)|variables\.txt|manifest\.json|modlist\.html|""" +
                    """server-setup-config\.yaml|serverstarter\.lock|minecraftinstance\.json|""" +
                    """fabric-server-launcher\.properties|user_jvm_args\.txt|eula\.txt""",
                RegexOption.IGNORE_CASE,
            )
    }
}
