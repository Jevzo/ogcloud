package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.runtime.ArtifactFetcher
import io.ogwars.cloud.controller.runtime.HttpStatusException
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.net.URI

/** Finds the file of a modpack's version on Modrinth (D-0266). */
@Component
class ModrinthPacks(
    private val fetcher: ArtifactFetcher,
    private val properties: ImportProperties,
) {
    private val mapper = JsonMapper.builder().build()

    fun find(versionId: String): PackSource.Download {
        val json =
            try {
                fetcher.open(properties.modrinthApi.resolve("/v2/version/$versionId")).use { it.readAllBytes() }
            } catch (e: HttpStatusException) {
                if (e.status == NOT_FOUND) throw PackRefusedException("Modrinth has no version $versionId")
                throw e
            }
        val files = mapper.readTree(json).path("files").values()
        // Without a primary file the first one stands for the version, as Modrinth's API documents.
        val file = files.find { it.path("primary").asBoolean(false) } ?: files.firstOrNull()
        if (file == null || !file.path("filename").asString("").endsWith(PACK)) {
            throw PackRefusedException("Modrinth's version $versionId is not a modpack")
        }
        val url = URI(file.path("url").asString())
        if (!properties.allows(url)) throw PackRefusedException("Modrinth's version $versionId is not on its own hosts")
        val hashes = file.path("hashes")
        return PackSource.Download(
            url,
            hashes.path("sha1").asString(),
            hashes.path("sha512").asString(),
        )
    }

    private companion object {
        const val NOT_FOUND = 404
        const val PACK = ".mrpack"
    }
}
