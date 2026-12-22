package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import org.springframework.stereotype.Component

/**
 * A server pack as CurseForge offers them (D-0265): a server's directory in a zip, without any fixed format. The template
 * keeps the world, the settings, the mods and whatever else the pack brings, but not what OgCloud's image provides, and
 * no player lists, since a stranger's operators would be operators here (D-0280).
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
        val files = filesByPath(pack.entries)
        val texts = Texts(pack, files)
        refuseOtherPacks(files.keys, texts)
        val kept = files.filterKeys { !leftOut(it) }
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
                    "left out the pack's operators, whitelist or bans".takeIf { files.keys.any(PLAYER_LIST::matches) },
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
        fun of(path: String): String? = files[path]?.let { pack.read(it.name) }?.decodeToString()
    }

    /**
     * The pack's files below the server's directory. Old Windows tools write backslashes, and many packs put everything
     * into one folder of their own.
     */
    private fun filesByPath(entries: List<PackEntry>): Map<String, PackEntry> {
        var files =
            entries
                .map { it.name.replace('\\', '/') to it }
                .filterNot { (name, _) -> name.endsWith('/') || JUNK.containsMatchIn(name) }
                .associate { (name, entry) -> rules.serverPath(name) to entry }
        while (true) {
            val folder =
                files.keys
                    .map { it.substringBefore('/', "") }
                    .distinct()
                    .singleOrNull() ?: return files
            if (folder.isEmpty() || folder.lowercase() in SERVER_FOLDERS) return files
            // Checked again, as the path is a new one without its folder.
            files = files.mapKeys { (path, _) -> rules.serverPath(path.removePrefix("$folder/")) }
        }
    }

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
        if ('/' in path) {
            path.substringBefore('/').lowercase() in PROVIDED_FOLDERS
        } else {
            PROVIDED_FILE.matches(path) || PLAYER_LIST.matches(path)
        }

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
        val JUNK = Regex("""(^|/)(__MACOSX/|\.DS_Store$|Thumbs\.db$)""")

        /** What the server image provides, or a run of the pack left behind. */
        val PROVIDED_FOLDERS = setOf("libraries", "versions", ".fabric", "logs", "crash-reports", ".mixin.out")

        /** Folders that belong to a server, so a pack that holds only one of them is not wrapped in it. */
        val SERVER_FOLDERS =
            PROVIDED_FOLDERS + setOf("mods", "config", "defaultconfigs", "kubejs", "datapacks", "world")

        /** In the server's directory itself: server jars, start scripts and the files that describe the pack. */
        val PROVIDED_FILE =
            Regex(
                """.+\.(jar|jar\.log|sh|bat|cmd|ps1|command)|variables\.txt|manifest\.json|modlist\.html|""" +
                    """server-setup-config\.yaml|serverstarter\.lock|minecraftinstance\.json|user_jvm_args\.txt|eula\.txt""",
                RegexOption.IGNORE_CASE,
            )

        /** Minecraft's lists of players, those of old versions included, which a server would convert. */
        val PLAYER_LIST =
            Regex(
                """(ops|whitelist|white-list|banned-players|banned-ips|usercache|usernamecache)\.(json|txt)""",
                RegexOption.IGNORE_CASE,
            )
    }
}
