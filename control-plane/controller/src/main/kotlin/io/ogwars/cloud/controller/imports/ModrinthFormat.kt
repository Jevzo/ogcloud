package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.imports.PackIndex.Companion.printable
import io.ogwars.cloud.domain.job.JobKinds
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import org.springframework.stereotype.Component
import java.net.URI

/** A `.mrpack`: its index's files, which `overrides/` replaces, and `server-overrides/` both (D-0266). */
@Component
class ModrinthFormat(
    private val rules: PackRules,
    private val properties: ImportProperties,
) : PackFormat {
    override val id = JobKinds.MODRINTH_PACK

    override fun plan(
        pack: PackContent,
        profile: RuntimeProfile,
    ): PackPlan {
        val json = pack.read(PackIndex.FILE_NAME) ?: refuse("Not a Modrinth pack: it has no ${PackIndex.FILE_NAME}")
        val index = PackIndex.parse(json)
        val warnings = rules.compatibility(needs(index), profile) + unknownNeeds(index)
        val files = mutableMapOf<String, PackSource>()
        var bytes = 0L
        index.files.filter(PackFile::onServers).forEach { file ->
            files[rules.serverPath(file.path)] = PackSource.Download(allowed(file), file.sha1, file.sha512)
            bytes += file.sizeBytes
        }
        OVERRIDES.forEach { directory ->
            pack.entries.filter { it.name.startsWith(directory) }.forEach { entry ->
                files[rules.serverPath(entry.name.removePrefix(directory))] = PackSource.Entry(entry.name)
                bytes += entry.sizeBytes
            }
        }
        return rules.finish("${index.name} ${index.version}".trim(), files, bytes, warnings, profile)
    }

    private fun needs(index: PackIndex): PackNeeds {
        val minecraft = index.dependencies[MINECRAFT] ?: refuse("The pack names no Minecraft version")
        val loaders = index.dependencies.filterKeys(PackRules.LOADERS::containsKey)
        val (loader, version) = loaders.entries.singleOrNull() ?: refuse("The pack must name one mod loader")
        return PackNeeds(minecraft, loader, version)
    }

    private fun unknownNeeds(index: PackIndex): List<String> =
        (index.dependencies.keys - PackRules.LOADERS.keys - MINECRAFT).map {
            "the pack also needs ${printable(it)}, which OgCloud does not know"
        }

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

    private fun refuse(reason: String): Nothing = throw PackRefusedException(reason)

    private companion object {
        const val MINECRAFT = "minecraft"

        /** In the order they apply; `client-overrides/` is not for servers. */
        val OVERRIDES = listOf("overrides/", "server-overrides/")
    }
}
