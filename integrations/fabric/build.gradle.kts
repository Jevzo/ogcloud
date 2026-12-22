plugins {
    id("ogcloud.mod")
    // Applied without a version: the settings plugin that declares its repositories put it on the classpath (D-0269).
    id("net.fabricmc.fabric-loom")
}

dependencies {
    minecraft(libs.minecraft)
    implementation(libs.fabric.loader)
    // The runtime bundle carries both mods (D-0079).
    compileOnly(libs.fabric.api)
    compileOnly(libs.fabric.permissions.api)
    compileOnly(project(":integrations:vanilla"))
    compileOnly(project(":integrations:node-core")) { exclude(group = "com.google.guava") }

    "shade"(project(":integrations:vanilla")) { isTransitive = false }
    "shade"(project(":integrations:node-core"))
    "shade"(project(":integrations:npc")) { isTransitive = false }
    "shade"(libs.adventure.api)
}

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("fabric.mod.json") { expand("version" to version) }
}
