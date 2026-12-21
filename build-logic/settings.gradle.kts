dependencyResolutionManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        // Fabric's Loom is published only there (D-0124, D-0269).
        exclusiveContent {
            forRepository { maven("https://maven.fabricmc.net/") { name = "fabric" } }
            filter { includeGroupAndSubgroups("net.fabricmc") }
        }
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"
