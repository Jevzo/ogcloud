import org.gradle.api.Project
import org.gradle.kotlin.dsl.named
import org.gradle.language.jvm.tasks.ProcessResources

private const val DEVELOPMENT_VERSION = "0.0.0-dev"

/** The platform's one version (D-0029): image and release builds name it, every other build carries git's (D-0197). */
internal fun Project.platformVersion(): String =
    providers.gradleProperty("ogcloudVersion").getOrElse(DEVELOPMENT_VERSION)

/** Fills `${version}` in a plugin's or mod's [descriptors], which servers show and the gateway logs. */
internal fun Project.writeVersionInto(vararg descriptors: String) {
    val version = platformVersion()
    tasks.named<ProcessResources>("processResources") {
        inputs.property("version", version)
        filesMatching(descriptors.toList()) { expand(mapOf("version" to version)) }
    }
}
