import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.gradle.api.Project

/** Generated from contracts/runtime-profiles.yaml, where `codegen servers` bumps the loaders. */
private const val BAKE_FILE = "images/docker-bake.json"

/**
 * The mod loader version the server image of [platform] runs on Minecraft [minecraft], so a mod is built against what
 * its servers have.
 */
fun Project.imageLoaderVersion(
    platform: String,
    minecraft: String,
): String {
    val file = rootProject.layout.projectDirectory.file(BAKE_FILE)
    val bake = JsonSlurper().parseText(providers.fileContents(file).asText.get()) as Map<*, *>
    val target = "$platform-${minecraft.replace('.', '_')}"
    val args = ((bake["target"] as Map<*, *>)[target] as Map<*, *>?)?.get("args") as Map<*, *>?
    return args?.get("LOADER_VERSION") as String?
        ?: throw GradleException("$BAKE_FILE has no loader version for $target; see contracts/runtime-profiles.yaml")
}
