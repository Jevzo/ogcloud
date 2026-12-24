package io.ogwars.cloud.controller.runtime

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.listDirectoryEntries

private const val PREFIX = "ogcloud-work-"

/** A file that is gone after [use]. */
fun <T> withTempFile(use: (Path) -> T): T {
    val file = Files.createTempFile(PREFIX, null)
    try {
        return use(file)
    } finally {
        file.deleteIfExists()
    }
}

/**
 * Deletes what a controller that was killed left behind. A pod's `/tmp` outlives its containers, and a few half-done
 * imports would fill it.
 */
@Component
class TemporaryFiles {
    init {
        val left = Path.of(System.getProperty("java.io.tmpdir")).listDirectoryEntries("$PREFIX*")
        left.forEach { it.deleteIfExists() }
        if (left.isNotEmpty()) LoggerFactory.getLogger(javaClass).info("Deleted {} files of an earlier run", left.size)
    }
}
