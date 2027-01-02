pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        // build-logic's Loom, which the settings plugin below applies, is published only there (D-0269).
        exclusiveContent {
            forRepository { maven("https://maven.fabricmc.net/") { name = "fabric" } }
            filter { includeGroupAndSubgroups("net.fabricmc") }
        }
    }
}

plugins {
    id("ogcloud.mod-repositories")
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
        // Plugin APIs come only from their publishers' repositories, each limited to its own groups (D-0124).
        exclusiveContent {
            forRepository { maven("https://repo.papermc.io/repository/maven-public/") { name = "papermc" } }
            filter {
                includeGroup("com.velocitypowered")
                includeGroup("io.papermc.paper")
                // paper-api's own dependencies, published there rather than on Maven Central.
                includeGroup("com.mojang")
                includeGroup("net.md-5")
            }
        }
        exclusiveContent {
            forRepository { maven("https://repo.viaversion.com/") { name = "viaversion" } }
            filter { includeGroup("com.viaversion") }
        }
        exclusiveContent {
            forRepository { maven("https://repo.codemc.io/repository/maven-releases/") { name = "codemc" } }
            filter { includeGroup("com.github.retrooper") }
        }
        // PandaSpigot publishes its API only as a snapshot, pinned by timestamp (D-0124).
        exclusiveContent {
            forRepository { maven("https://repo.hpfxd.com/releases/") { name = "hpfxd" } }
            filter { includeGroup("com.hpfxd.pandaspigot") }
        }
    }
}

rootProject.name = "ogcloud"

include(":contracts")
include(":contracts:text")
include(":control-plane:domain")
include(":control-plane:persistence")
include(":control-plane:livestate")
include(":control-plane:messaging")
include(":control-plane:storage")
include(":control-plane:service-support")
include(":control-plane:controller")
include(":control-plane:api")
include(":integrations:sdk")
include(":integrations:node-client")
include(":integrations:node-core")
include(":integrations:npc")
include(":integrations:portal")
include(":integrations:bukkit")
include(":integrations:velocity")
include(":integrations:vanilla")
include(":integrations:fabric")
include(":integrations:neoforge")
include(":integrations:paper")
include(":integrations:legacy-paper")
include(":images:smoke-test")
include(":docs:examples")
include(":examples:api")
include(":examples:core")
include(":examples:proxy")
include(":examples:paper")
include(":examples:lobby")
