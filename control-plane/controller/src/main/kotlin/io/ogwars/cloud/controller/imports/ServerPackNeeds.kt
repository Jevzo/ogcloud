package io.ogwars.cloud.controller.imports

import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * Finds out what a server pack was made for. Nothing obliges a pack to say, so this asks the files that packs carry, the
 * most telling first: what a generator or launcher wrote down, then the names of installers and libraries.
 */
class ServerPackNeeds(
    private val paths: Set<String>,
    /** A file's text by its path in the pack; null when it is not there. */
    private val text: (String) -> String?,
) {
    fun read(): PackNeeds {
        val sources =
            listOfNotNull(variables(), manifest(), setupConfig()) + neoForgeFiles() + fabricFiles() + forgeFiles()
        val loader = sources.firstNotNullOfOrNull { it.loader }
        val version = sources.filter { it.loader == loader }.firstNotNullOfOrNull { it.loaderVersion }
        val minecraft =
            sources.firstNotNullOfOrNull { it.minecraft }
                ?: version?.takeIf { loader == PackRules.NEOFORGE }?.let(::minecraftOfNeoForge)
        return PackNeeds(minecraft, loader, version)
    }

    /** ServerPackCreator's settings for its start scripts. */
    private fun variables(): PackNeeds? {
        val lines = text("variables.txt")?.lines() ?: return null
        val values =
            lines.filter { '=' in it }.associate {
                it.substringBefore('=').trim() to
                    it.substringAfter('=').trim(' ', '"')
            }
        return PackNeeds(
            values["MINECRAFT_VERSION"].orNull(),
            loaderNamed(values["MODLOADER"]),
            values["MODLOADER_VERSION"].orNull(),
        )
    }

    /** Two unrelated files share this name: ServerPackCreator's own, and CurseForge's of the pack for players. */
    private fun manifest(): PackNeeds? {
        val root = json("manifest.json") ?: return null
        val minecraft = root.path("minecraft")
        val loaders = minecraft.path("modLoaders").values()
        val primary = (loaders.find { it.path("primary").asBoolean(false) } ?: loaders.firstOrNull())?.path("id")
        val id = primary?.asString("").orEmpty()
        return PackNeeds(
            root.path("minecraftVersion").asString("").orNull() ?: minecraft.path("version").asString("").orNull(),
            loaderNamed(root.path("modloader").asString("")) ?: loaderNamed(id.substringBefore('-')),
            root.path("modloaderVersion").asString("").orNull() ?: id.substringAfter('-', "").orNull(),
        )
    }

    /** ServerStarter's settings. */
    private fun setupConfig(): PackNeeds? {
        val config = text(SETUP_CONFIG) ?: return null
        val installer = yamlValue(config, "installerUrl").orEmpty()
        val loader = listOf("neoforge", "fabric", "quilt", "forge").find { it in installer.lowercase() }
        return PackNeeds(yamlValue(config, "mcVersion"), loaderNamed(loader), yamlValue(config, "loaderVersion"))
    }

    private fun neoForgeFiles(): List<PackNeeds> {
        val scripted =
            START_SCRIPTS.mapNotNull(text).flatMap {
                NEOFORGE_VARIABLE.findAll(it) +
                    NEOFORGE_LIBRARY.findAll(it)
            }
        val named = paths.mapNotNull { NEOFORGE_LIBRARY.find(it) ?: NEOFORGE_INSTALLER.find(it) }
        return needs(PackRules.NEOFORGE, (scripted + named).map { null to it.groupValues[1] })
    }

    private fun fabricFiles(): List<PackNeeds> {
        val launchers = paths.mapNotNull(FABRIC_LAUNCHER::find).map { it.groupValues[1] to it.groupValues[2] }
        val servers = paths.mapNotNull(FABRIC_SERVER::find).map { it.groupValues[2] to it.groupValues[1] }
        val libraries = paths.mapNotNull(FABRIC_LIBRARY::find).map { null to it.groupValues[1] }
        return needs(PackRules.FABRIC, launchers + servers) + needs(PackRules.FABRIC, libraries)
    }

    private fun forgeFiles(): List<PackNeeds> =
        needs(
            PackRules.FORGE,
            paths
                .mapNotNull { FORGE_LIBRARY.find(it) ?: FORGE_INSTALLER.find(it) }
                .map { it.groupValues[1] to it.groupValues[2] },
        )

    /** Leftovers of an update name several versions; then only the loader itself is certain. */
    private fun needs(
        loader: String,
        found: List<Pair<String?, String>>,
    ): List<PackNeeds> {
        val (minecraft, version) = found.distinct().singleOrNull() ?: (null to null)
        return if (found.isEmpty()) emptyList() else listOf(PackNeeds(minecraft, loader, version))
    }

    private fun json(path: String): JsonNode? =
        text(path)?.let {
            try {
                mapper.readTree(it)
            } catch (_: JacksonException) {
                // A file that cannot be read tells nothing; the pack may still say it elsewhere.
                null
            }
        }

    private fun loaderNamed(name: String?): String? =
        when (val id = name?.trim()?.lowercase().orNull()) {
            "fabric" -> PackRules.FABRIC

            "quilt" -> PackRules.QUILT

            // Any other name stays as it is and fits no group.
            else -> id
        }

    private fun String?.orNull(): String? = this?.trim()?.ifEmpty { null }

    companion object {
        const val SETUP_CONFIG = "server-setup-config.yaml"
        val START_SCRIPTS = listOf("run.sh", "startserver.sh", "start.sh")
        private val mapper = JsonMapper.builder().build()
        private val NEOFORGE_VARIABLE = Regex("""NEOFORGE_VERSION=["']?([0-9][^\s"']*)""")
        private val NEOFORGE_LIBRARY = Regex("""libraries/net/neoforged/neoforge/([^/]+)/""")
        private val NEOFORGE_INSTALLER = Regex("""^neoforge-(.+)-installer\.jar$""")
        private val FABRIC_LAUNCHER = Regex("""^fabric-server-mc\.([^-]+)-loader\.([^-]+)-launcher\.[^-]+\.jar$""")
        private val FABRIC_SERVER = Regex("""^\.fabric/server/fabric-loader-server-([^-]+)-minecraft-([^-]+)\.jar$""")
        private val FABRIC_LIBRARY = Regex("""^libraries/net/fabricmc/fabric-loader/([^/]+)/""")
        private val FORGE_LIBRARY = Regex("""^libraries/net/minecraftforge/forge/([^/-]+)-([^/]+)/""")
        private val FORGE_INSTALLER = Regex("""^forge-([^-]+)-(.+)-installer\.jar$""")

        /** A plain `key: value` line, enough for ServerStarter's flat settings; null when it is missing or empty. */
        fun yamlValue(
            yaml: String,
            key: String,
        ): String? =
            yaml
                .lineSequence()
                .map(String::trim)
                .find { it.startsWith("$key:") }
                ?.removePrefix("$key:")
                ?.substringBefore(" #")
                ?.trim(' ', '\t', '"', '\'')
                ?.ifEmpty { null }

        /** NeoForge's versions start with Minecraft's, without the leading `1.` it had before 2026. */
        fun minecraftOfNeoForge(version: String): String? {
            val (major, minor, patch) =
                Regex("""^(\d+)\.(\d+)(?:\.(\d+))?""").find(version)?.destructured?.toList()
                    ?: return null
            return if ((major.toIntOrNull() ?: return null) >= FIRST_YEAR) {
                listOf(major, minor, patch).filterIndexed { i, part -> i < 2 || part !in setOf("", "0") }
            } else {
                listOf("1", major, minor).filterIndexed { i, part -> i < 2 || part != "0" }
            }.joinToString(".")
        }

        private const val FIRST_YEAR = 26
    }
}
