import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact
import org.gradle.work.DisableCachingByDefault
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Writes the [lines] of [listLicenses]. */
@DisableCachingByDefault(because = "it copies what is known already")
internal abstract class WriteLicenses : DefaultTask() {
    @get:Input
    abstract val lines: ListProperty<String>

    @get:OutputFile
    abstract val list: RegularFileProperty

    @TaskAction
    fun write() = list.get().asFile.writeText(lines.get().joinToString("") { "$it\n" })
}

/**
 * `writeLicenses` lists the libraries of others in [configuration], which the module's jar carries: name, version, licences,
 * address and jar, as `data-plane/pkg/cmd/notices` reads them for the texts that come along (D-0360).
 */
internal fun Project.listLicenses(configuration: Configuration) {
    tasks.register<WriteLicenses>("writeLicenses") {
        description = "List the bundled libraries with their licences in build/licenses.tsv"
        list.set(layout.buildDirectory.file("licenses.tsv"))
        // Asked for only when the task runs: which parents a POM has shows only while it is read.
        lines.set(provider { bundledLibraries(configuration) })
    }
}

private fun Project.bundledLibraries(configuration: Configuration): List<String> {
    val poms = Poms(this)
    return configuration.incoming
        .artifactView { componentFilter { it is ModuleComponentIdentifier } }
        .artifacts.artifacts
        .map { artifact ->
            val library = artifact.id.componentIdentifier as ModuleComponentIdentifier
            val said = poms.withParents(library.group, library.module, library.version).toList()
            listOf(
                "${library.group}:${library.module}",
                library.version,
                said.firstNotNullOfOrNull(Element::licenses).orEmpty().joinToString("|"),
                said.firstNotNullOfOrNull(Element::address).orEmpty(),
                artifact.file.path,
            ).joinToString("\t")
        }.distinct()
        .sorted()
}

/** Reads what libraries say about themselves. */
private class Poms(
    private val project: Project,
) {
    private val read = mutableMapOf<String, Element?>()

    /** A library's own POM, then those it leaves the rest to. */
    fun withParents(
        group: String,
        module: String,
        version: String,
    ): Sequence<Element> =
        generateSequence(pom(group, module, version)) { pom ->
            pom.child("parent")?.let { pom(it.text("groupId"), it.text("artifactId"), it.text("version")) }
        }

    private fun pom(
        group: String?,
        module: String?,
        version: String?,
    ): Element? =
        read.getOrPut("$group:$module:$version") {
            if (group == null || module == null || version == null) return@getOrPut null
            project.dependencies
                .createArtifactResolutionQuery()
                .forModule(group, module, version)
                .withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java)
                .execute()
                .resolvedComponents
                .flatMap { it.getArtifacts(MavenPomArtifact::class.java) }
                .filterIsInstance<ResolvedArtifactResult>()
                .firstOrNull()
                ?.let { parse(it.file) }
        }

    private fun parse(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return factory.newDocumentBuilder().parse(file).documentElement
    }
}

private fun Element.licenses(): List<String>? =
    child("licenses")?.children("license")?.mapNotNull { it.text("name") }?.ifEmpty { null }

private fun Element.address(): String? = (text("url") ?: child("scm")?.text("url"))?.takeUnless { "\${" in it }

private fun Element.children(name: String): List<Element> =
    (0 until childNodes.length).map(childNodes::item).filterIsInstance<Element>().filter { it.tagName == name }

private fun Element.child(name: String): Element? = children(name).firstOrNull()

private fun Element.text(name: String): String? =
    child(name)
        ?.textContent
        ?.trim()
        ?.replace(Regex("\\s+"), " ")
        ?.ifEmpty { null }
