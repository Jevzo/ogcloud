package io.ogwars.cloud.controller.imports

import io.ogwars.cloud.controller.config.BedrockProperties
import io.ogwars.cloud.controller.config.ImportProperties
import io.ogwars.cloud.controller.config.RuntimeProperties
import io.ogwars.cloud.controller.runtime.CatalogBundlePlan
import io.ogwars.cloud.domain.runtime.RuntimeProfile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

class ServerPackFormatTest {
    private val fabric = requireNotNull(RuntimeProfile.find("fabric-26.3"))
    private val neoforge = requireNotNull(RuntimeProfile.find("neoforge-26.3"))
    private val format =
        ServerPackFormat(PackRules(CatalogBundlePlan(RuntimeProperties(), BedrockProperties()), ImportProperties()))

    /** Says what the Fabric group runs, as ServerPackCreator writes it. */
    private val variables =
        "MINECRAFT_VERSION=26.3\nMODLOADER=Fabric\nMODLOADER_VERSION=${fabric.loader}\nJAVA_ARGS=\"-Xmx4G\"\n"

    @Test
    fun `keeps the server's own files and leaves out what the image provides`() {
        val plan =
            plan(
                "variables.txt" to variables,
                "mods/a.jar" to "",
                "config/a.toml" to "",
                "kubejs/server_scripts/a.js" to "",
                "world/level.dat" to "",
                "server.properties" to "",
                "server-icon.png" to "",
                "something-new.cfg" to "",
                "world/ops.json" to "",
                "fabric-server-launch.jar" to "",
                "server.jar" to "",
                "libraries/a/b.jar" to "",
                "versions/26.3/server.jar" to "",
                ".fabric/server/x.jar" to "",
                "logs/latest.log" to "",
                "cache/mojang.jar" to "",
                "start.sh" to "java -jar server.jar",
                "START.BAT" to "",
                "eula.txt" to "eula=true",
                "user_jvm_args.txt" to "# -Xmx4G",
                "modlist.html" to "",
            )

        plan.files.keys shouldContainExactly
            setOf(
                "config/a.toml",
                "kubejs/server_scripts/a.js",
                "mods/a.jar",
                "server-icon.png",
                "server.properties",
                "something-new.cfg",
                "world/level.dat",
                "world/ops.json",
            )
        plan.warnings shouldBe emptyList()
    }

    @Test
    fun `a stranger's operators never get in`() {
        val lists =
            listOf("ops.json", "whitelist.json", "banned-players.json", "banned-ips.json", "usercache.json", "ops.txt")

        val plan = plan("variables.txt" to variables, "mods/a.jar" to "", *lists.map { it to "[]" }.toTypedArray())

        plan.files.keys shouldContainExactly setOf("mods/a.jar")
        plan.warnings shouldBe listOf("left out the pack's operators, whitelist or bans")
        // Also not from a folder around the server, with other letters or behind another spelling of the path.
        listOf("My Pack/OPS.json", "My Pack/./ops.json", "My Pack//ops.json", "My Pack\\ops.json").forEach {
            plan("My Pack/mods/a.jar" to "", it to "[]").files.keys shouldContainExactly setOf("mods/a.jar")
        }
        plan("A/B/mods/a.jar" to "", "A/B/ops.json" to "", "A/ops.json" to "").files.keys shouldContainExactly
            setOf("mods/a.jar")
    }

    @Test
    fun `folders around the server, backslashes and system files do not matter`() {
        val plan =
            plan(
                "ServerFiles-1.2\\pack\\mods\\a.jar" to "",
                "ServerFiles-1.2\\pack\\config\\a.toml" to "",
                "ServerFiles-1.2\\pack\\variables.txt" to variables,
                "ServerFiles-1.2\\pack\\mods\\" to "",
                "__MACOSX/ServerFiles-1.2/._pack" to "",
                "ServerFiles-1.2/.DS_Store" to "",
            )

        plan.files["mods/a.jar"] shouldBe PackSource.Entry("ServerFiles-1.2\\pack\\mods\\a.jar")
        // Windows editors put a mark in front of a text.
        plan("mods/a.jar" to "", "variables.txt" to "\uFEFF$variables").warnings shouldBe emptyList()
        plan.files.keys shouldContainExactly setOf("config/a.toml", "mods/a.jar")
        plan.warnings shouldBe emptyList()
    }

    @Test
    fun `files beside the server's folder do not hide it`() {
        val plan =
            plan("Server/mods/a.jar" to "", "Server/config/a.toml" to "", "README.txt" to "", "desktop.ini" to "")

        plan.files.keys shouldContainExactly setOf("config/a.toml", "mods/a.jar")
        refusal("one/mods/a.jar" to "", "two/mods/b.jar" to "") shouldContain "more than one server"
    }

    @Test
    fun `a name no disk can hold matters only where it is kept`() {
        val long = "x".repeat(300)

        plan("mods/a.jar" to "", "logs/$long.log" to "").files.keys shouldContainExactly setOf("mods/a.jar")
        refusal("mods/a.jar" to "", "config/$long.toml" to "") shouldContain "too long"
        refusal("mods/a.jar" to "", "a/".repeat(30_000) + "b.txt" to "") shouldContain "too long"
        plan("a/".repeat(30_000) + "mods/a.jar" to "").files.keys shouldContainExactly setOf("mods/a.jar")
    }

    @Test
    fun `hostile text is read in no time and is no reason to try again`() {
        val lines = "\n".repeat(4_000_000)
        val name = "fabric-server-mc." + "-loader.-launcher.".repeat(50)

        assertTimeoutPreemptively(Duration.ofSeconds(10)) {
            plan("mods/a.jar" to "", "server-setup-config.yaml" to lines, "variables.txt" to lines, "run.sh" to lines)
            val names = (0..5_000).map { "$name$it.jar.log" to "" }.toTypedArray()
            plan("mods/a.jar" to "", *names)
        }
    }

    @Test
    fun `a pack of mods alone is not taken for a folder around a server`() {
        val plan = plan("mods/a.jar" to "", "mods/b.jar" to "")

        plan.files.keys shouldContainExactly setOf("mods/a.jar", "mods/b.jar")
        plan.warnings.single() shouldBe
            "the pack does not name its Minecraft version or mod loader, so the group's fabric-26.3 is assumed"
    }

    @ParameterizedTest
    @MethodSource("sources")
    fun `reads what the pack was made for`(source: Source) {
        val texts = source.files.toMap()

        ServerPackNeeds(texts.keys, texts::get).read() shouldBe source.needs
    }

    @Test
    fun `packs for another Minecraft or loader are refused`() {
        refusal("mods/a.jar" to "", "variables.txt" to variables.replace("26.3", "1.21.1")) shouldContain
            "for Minecraft 1.21.1"
        refusal("mods/a.jar" to "", "libraries/net/neoforged/neoforge/26.3.0.119/x.jar" to "") shouldContain
            "needs neoforge 26.3.0.119"
        refusal("mods/a.jar" to "", "forge-1.20.1-47.2.0-installer.jar" to "") shouldContain "needs forge 47.2.0"
        refusal("mods/a.jar" to "", "variables.txt" to "MODLOADER=LegacyFabric") shouldContain "needs legacyfabric"
    }

    @Test
    fun `another loader version is a warning, and a NeoForge pack fits its group`() {
        plan("mods/a.jar" to "", "variables.txt" to variables.replace("${fabric.loader}", "0.19.4")).warnings shouldBe
            listOf("the pack asks for fabric-loader 0.19.4, the server runs ${fabric.loader}")
        val pack = mapOf("mods/a.jar" to "", "neoforge-${neoforge.loader}-installer.jar" to "")

        format.plan(MapContent(pack.mapValues { it.value.toByteArray() }), neoforge).warnings shouldBe emptyList()
    }

    @Test
    fun `packs that are something else say what they are`() {
        refusal("modrinth.index.json" to "{}", "overrides/mods/a.jar" to "") shouldContain "Modrinth pack"
        val manifest = """{"manifestType": "minecraftModpack"}"""
        refusal("manifest.json" to manifest, "overrides/mods/a.jar" to "") shouldContain "pack for players"
        refusal("config/a.toml" to "", "server.properties" to "") shouldBe "The server pack holds no mods"
    }

    @Test
    fun `packs that download their mods are refused, or said to be incomplete`() {
        val starter = "install:\n  mcVersion: 26.3\n  modpackUrl: https://example.com/pack.zip\n"
        val packwiz = "java -jar packwiz-installer-bootstrap.jar -g -s server https://example.com/pack.toml"

        refusal("server-setup-config.yaml" to starter) shouldContain "downloads them"
        refusal("config/a.toml" to "", "start.sh" to packwiz) shouldContain "downloads them"
        plan("mods/a.jar" to "", "server-setup-config.yaml" to starter).warnings.last() shouldContain "download more"
        val unused = starter.replace("https://example.com/pack.zip", "")
        val warnings = plan("mods/a.jar" to "", "server-setup-config.yaml" to unused).warnings
        warnings.joinToString() shouldNotContain "download"
    }

    @Test
    fun `the pack's JVM arguments are only mentioned`() {
        val warnings =
            plan(
                "variables.txt" to variables,
                "mods/a.jar" to "",
                "user_jvm_args.txt" to "# old\n-Xmx6G",
            ).warnings

        warnings shouldBe listOf("left out the pack's JVM arguments; the group has its own")
    }

    @ParameterizedTest
    @ValueSource(strings = ["../evil.txt", "config/../../evil", "/etc/passwd", "C:\\evil.txt", ".ogcloud/template"])
    fun `paths that leave the server directory are refused`(path: String) {
        refusal("mods/a.jar" to "", path to "") shouldContain "not a path below the server"
        // Beside the server's own folder they are not part of it.
        plan("pack/mods/a.jar" to "", path to "").files.keys shouldContainExactly setOf("mods/a.jar")
    }

    private fun plan(vararg files: Pair<String, String>) =
        format.plan(MapContent(files.associate { (path, text) -> path to text.toByteArray() }), fabric)

    private fun refusal(vararg files: Pair<String, String>): String =
        shouldThrow<PackRefusedException> { plan(*files) }.message.orEmpty()

    /** Files as real packs hold them, and what they say. */
    data class Source(
        val needs: PackNeeds,
        val files: List<Pair<String, String>>,
    )

    companion object {
        private fun source(
            minecraft: String?,
            loader: String?,
            version: String?,
            vararg files: Pair<String, String>,
        ) = Source(PackNeeds(minecraft, loader, version), files.toList())

        @JvmStatic
        fun sources() =
            listOf(
                source(null, null, null, "mods/a.jar" to "", "manifest.json" to "not json"),
                source(
                    "26.2",
                    "fabric-loader",
                    "0.19.5",
                    "variables.txt" to "MINECRAFT_VERSION=26.2\nMODLOADER=Fabric\nMODLOADER_VERSION=\"0.19.5\"",
                ),
                source(
                    "26.3",
                    "neoforge",
                    "26.3.0.119",
                    "manifest.json" to
                        """{"minecraftVersion": "26.3", "modloader": "NeoForge", "modloaderVersion": "26.3.0.119"}""",
                ),
                source(
                    "1.21.1",
                    "neoforge",
                    "21.1.233",
                    "manifest.json" to
                        """{"minecraft": {"version": "1.21.1", "modLoaders": [{"id": "neoforge-21.1.233"}]}}""",
                ),
                // Craftoria 2 leaves mcVersion empty.
                source(
                    "26.1.2",
                    "neoforge",
                    "26.1.2.97",
                    "server-setup-config.yaml" to
                        "install:\n  mcVersion:\n  loaderVersion: 26.1.2.97 # pinned\n" +
                        "  installerUrl: \"https://maven.neoforged.net/neoforge-installer.jar\"\n",
                ),
                source("26.3", "neoforge", "26.3.0.119", "libraries/net/neoforged/neoforge/26.3.0.119/a.jar" to ""),
                source(null, "neoforge", "99999999999.1", "run.sh" to "NEOFORGE_VERSION=99999999999.1"),
                source("1.20.4", "neoforge", "20.4.237", "neoforge-20.4.237-installer.jar" to ""),
                source("26.3.1", "neoforge", "26.3.1.4", "neoforge-26.3.1.4-installer.jar" to ""),
                source("26.3", "neoforge", "26.3.0.119", "startserver.sh" to "NEOFORGE_VERSION=26.3.0.119\nset -e"),
                source(
                    "1.21",
                    "neoforge",
                    "21.0.167",
                    "run.sh" to "java @libraries/net/neoforged/neoforge/21.0.167/unix_args.txt",
                ),
                // An update left its old libraries behind.
                source(
                    null,
                    "neoforge",
                    null,
                    "libraries/net/neoforged/neoforge/26.3.0.119/a.jar" to "",
                    "libraries/net/neoforged/neoforge/26.3.0.96/a.jar" to "",
                ),
                source(
                    "26.3",
                    "fabric-loader",
                    "0.20.1",
                    "fabric-server-mc.26.3-loader.0.20.1-launcher.1.1.2.jar" to "",
                ),
                source(
                    "26.3",
                    "fabric-loader",
                    "0.20.1",
                    ".fabric/server/fabric-loader-server-0.20.1-minecraft-26.3.jar" to "",
                ),
                source(null, "fabric-loader", "0.20.1", "libraries/net/fabricmc/fabric-loader/0.20.1/a.jar" to ""),
                source("1.20.1", "forge", "47.2.0", "libraries/net/minecraftforge/forge/1.20.1-47.2.0/a.jar" to ""),
            )
    }
}
