import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.gradle.api.Project

/** Generated from contracts/runtime-profiles.yaml, where `codegen servers` bumps the servers and loaders (D-0277). */
private const val BAKE_FILE = "images/docker-bake.json"

/** A server image's tag is `<server version>-<platform version>`, the latter still a bake variable. */
private val SERVER_VERSION = Regex(""":([^:]+)-\$\{VERSION}$""")

/**
 * The mod loader version the server image of [platform] runs on Minecraft [minecraft], so a mod is built against what
 * its servers have.
 */
fun Project.imageLoaderVersion(
    platform: String,
    minecraft: String,
): String {
    val target = "$platform-${minecraft.replace('.', '_')}"
    return (bakeTarget(target)["args"] as Map<*, *>?)?.get("LOADER_VERSION") as String? ?: missing("loader", target)
}

/** The server version the image of [target] runs, so a plugin is built against the API its servers have (D-0338). */
fun Project.imageServerVersion(target: String): String {
    val tag = (bakeTarget(target)["tags"] as List<*>?)?.firstOrNull() as String?
    return tag?.let(SERVER_VERSION::find)?.groupValues?.get(1) ?: missing("server", target)
}

private fun Project.bakeTarget(target: String): Map<*, *> {
    val file = rootProject.layout.projectDirectory.file(BAKE_FILE)
    val bake = JsonSlurper().parseText(providers.fileContents(file).asText.get()) as Map<*, *>
    return (bake["target"] as Map<*, *>)[target] as Map<*, *>? ?: emptyMap<Any, Any>()
}

private fun missing(
    what: String,
    target: String,
): Nothing = throw GradleException("$BAKE_FILE has no $what version for $target; see contracts/runtime-profiles.yaml")
