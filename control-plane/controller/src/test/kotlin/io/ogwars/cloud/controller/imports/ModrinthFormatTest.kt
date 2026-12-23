package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.config.RuntimeProperties
import io.ogwars.cloud.controller.imports.PackFixtures.CDN
import io.ogwars.cloud.controller.imports.PackFixtures.file
import io.ogwars.cloud.controller.imports.PackFixtures.index
import io.ogwars.cloud.controller.runtime.CatalogBundlePlan
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.util.unit.DataSize

class ModrinthFormatTest {
    private val fabric = requireNotNull(RuntimeProfile.find("fabric-26.3"))
    private val neoforge = requireNotNull(RuntimeProfile.find("neoforge-26.3"))

    @Test
    fun `server files, then overrides, then server overrides`() {
        val plan =
            plan(
                index(
                    listOf(
                        file("mods/a.jar"),
                        file("mods/optional.jar", server = "optional"),
                        file("mods/anywhere.jar", server = null),
                        file("mods/shaders.jar", server = "unsupported"),
                        file("config/a.toml"),
                    ),
                ),
                "overrides/config/a.toml",
                "overrides/config/b.toml",
                "server-overrides/config/b.toml",
                "client-overrides/options.txt",
                "README.md",
            )

        plan.files.keys shouldContainExactly
            setOf("config/a.toml", "config/b.toml", "mods/a.jar", "mods/anywhere.jar", "mods/optional.jar")
        plan.files["config/a.toml"] shouldBe PackSource.Entry("overrides/config/a.toml")
        plan.files["config/b.toml"] shouldBe PackSource.Entry("server-overrides/config/b.toml")
        plan.warnings shouldBe emptyList()
    }

    @Test
    fun `the pack's own Fabric API stays beside the bundle's, but OgCloud's files are its own`() {
        val plan =
            plan(
                index(
                    listOf(
                        file(
                            "mods/fabric-api-0.171.0.jar",
                            url = "$CDN/data/P7dR8mSH/versions/abcdefgh/fabric-api.jar",
                        ),
                        file("mods/fabric-api.jar"),
                    ),
                ),
                "overrides/mods/ogcloud-fabric.jar",
            )

        plan.files.keys shouldContainExactly setOf("mods/fabric-api-0.171.0.jar")
        plan.warnings shouldContainExactlyInAnyOrder
            listOf(
                "mods/fabric-api.jar",
                "mods/ogcloud-fabric.jar",
            ).map { "left out $it, since OgCloud writes that file" }
    }

    @Test
    fun `a stranger's operators get in neither as an override nor as a file`() {
        val plan =
            plan(
                index(listOf(file("mods/a.jar"), file("whitelist.json"))),
                "overrides/ops.json",
                "server-overrides/./OPS.json",
                "overrides/config/ops.json",
            )

        plan.files.keys shouldContainExactly setOf("config/ops.json", "mods/a.jar")
        plan.warnings shouldBe listOf("left out the pack's operators, whitelist or bans")
    }

    @Test
    fun `another loader version and unknown needs are warnings`() {
        val needs = mapOf("minecraft" to "26.3", "fabric-loader" to "0.19.4", "new-loader-api" to "2")

        val warnings = plan(index(listOf(file("mods/a.jar")), needs)).warnings

        warnings.size shouldBe 2
        warnings[0] shouldBe "the pack asks for fabric-loader 0.19.4, the server runs ${fabric.loader}"
        warnings[1] shouldContain "new-loader-api"
    }

    @ParameterizedTest
    @CsvSource(
        "fabric-loader, 0.20.1, 1.21.1, for Minecraft 1.21.1",
        "neoforge, 26.3.0.119, 26.3, needs neoforge",
        "forge, 47.2.0, 26.3, needs forge",
        "quilt-loader, 0.30.0, 26.3, needs quilt-loader",
        "other, 1, 26.3, must name one mod loader",
    )
    fun `a pack for another loader or Minecraft is refused`(
        loader: String,
        version: String,
        minecraft: String,
        reason: String,
    ) {
        val needs = mapOf("minecraft" to minecraft, loader to version)

        refusal(index(listOf(file("mods/a.jar")), needs)) shouldContain reason
    }

    @Test
    fun `a NeoForge pack fits a NeoForge group`() {
        val needs = mapOf("minecraft" to "26.3", "neoforge" to requireNotNull(neoforge.loader))

        val plan = format().plan(MapContent(index(listOf(file("mods/a.jar")), needs)), neoforge)

        plan.files.keys shouldContainExactly setOf("mods/a.jar")
        plan.warnings shouldBe emptyList()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "../evil.jar", "mods/../../evil.jar", "/etc/passwd", "C:/evil.jar", "mods\\evil.jar", ".ogcloud/template",
            "./", "mods/\u0000.jar",
        ],
    )
    fun `paths that leave the server directory are refused, from files and overrides alike`(path: String) {
        refusal(index(listOf(file(path)))) shouldContain "not a path below the server"
        refusal(index(), "overrides/$path") shouldContain "not a path below the server"
    }

    @Test
    fun `names no server's disk can hold are refused, without repeating them in full`() {
        val long = "mods/${"ä".repeat(130)}.jar"

        refusal(index(listOf(file(long)))) shouldContain "too long"
        refusal(index(listOf(file("a/".repeat(600) + "b")))) shouldContain "too long"
        refusal(index(listOf(file("mods/" + "x".repeat(100_000))))).length shouldBeLessThan 300
        refusal(index(listOf(file("mods/a.jar", url = "https://${"x".repeat(100_000)}/a.jar")))).length shouldBeLessThan
            300
    }

    @Test
    fun `a file that is also a directory is refused`() {
        refusal(index(listOf(file("config"))), "overrides/config/deep/a.toml") shouldContain
            "config as a file and as a directory"
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "https://evil.example/a.jar",
            "http://cdn.modrinth.com/a.jar",
            "https://cdn.modrinth.com@evil.example/a.jar",
            "https://cdn.modrinth.com:8443/a.jar",
            "not a url",
        ],
    )
    fun `files come only from the hosts the format names`(url: String) {
        refusal(index(listOf(file("mods/a.jar", url = url)))) shouldContain "can only be downloaded from"
    }

    @Test
    fun `an allowed mirror is used when the first is not`() {
        val urls = listOf("https://evil.example/a.jar", "https://GitHub.com/a/b/releases/download/1/a.jar")
        val index = index(listOf(file("mods/a.jar", change = mapOf("downloads" to urls))))

        (plan(index).files["mods/a.jar"] as PackSource.Download).url.toString() shouldBe urls[1]
    }

    @Test
    fun `empty, large and long packs are refused`() {
        refusal(index()) shouldContain "no files for a server"
        val two = index(listOf(file("mods/a.jar"), file("mods/b.jar")))
        refusal(two, properties = ImportProperties(maxFiles = 1)) shouldContain "at most 1"
        refusal(two, properties = ImportProperties(maxSize = DataSize.ofBytes(1))) shouldContain "unpacks to more than"
    }

    private fun format(properties: ImportProperties = ImportProperties()) =
        ModrinthFormat(PackRules(CatalogBundlePlan(RuntimeProperties(), BedrockProperties()), properties), properties)

    private fun plan(
        index: ByteArray,
        vararg entries: String,
        properties: ImportProperties = ImportProperties(),
    ) = format(properties).plan(MapContent(index, *entries), fabric)

    private fun refusal(
        index: ByteArray,
        vararg entries: String,
        properties: ImportProperties = ImportProperties(),
    ): String = shouldThrow<PackRefusedException> { plan(index, *entries, properties = properties) }.message.orEmpty()
}
