// Loom's and ModDevGradle's own repositories, which FAIL_ON_PROJECT_REPOS refuses in projects, come from their settings
// plugins; each serves only its own groups (D-0124, D-0269). Applied here, since the accessor generation would run a
// plugins block on a settings object that refuses new repositories.
pluginManager.apply("net.fabricmc.fabric-loom-repositories")
pluginManager.apply("net.neoforged.moddev.repositories")

dependencyResolutionManagement.repositories {
    named<MavenArtifactRepository>("Fabric") { content { includeGroupAndSubgroups("net.fabricmc") } }
    // NeoForm's toolchain still comes as net.minecraftforge artifacts.
    named<MavenArtifactRepository>("NeoForged Releases") {
        content {
            includeGroupAndSubgroups("net.neoforged")
            includeGroup("net.minecraftforge")
        }
    }
    named<MavenArtifactRepository>("Mojang Meta") { content { includeGroup("net.minecraft") } }
    listOf("Mojang", "Mojang Minecraft Libraries").forEach { mojang ->
        named<MavenArtifactRepository>(mojang) {
            content {
                includeGroupAndSubgroups("com.mojang")
                includeGroup("ca.weblite")
            }
        }
    }
}
