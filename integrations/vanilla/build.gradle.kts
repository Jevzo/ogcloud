plugins {
    id("ogcloud.vanilla-mod")
}

// What OgCloud's Fabric and NeoForge mods share on Minecraft's own classes (D-0261, D-0262). The mods shade
// node-core themselves; here it only compiles against Minecraft's classpath, whose strict Guava wins.
dependencies {
    compileOnly(project(":integrations:node-core")) { exclude(group = "com.google.guava") }
    compileOnly(project(":integrations:npc")) { exclude(group = "com.google.guava") }
    compileOnly(project(":integrations:portal")) { exclude(group = "com.google.guava") }
    // The tests never reach the gateway, so gRPC and its own Guava and Gson stay off Minecraft's classpath.
    // Nearest named colours come from Adventure, which the mods shade (D-0204).
    testImplementation(libs.adventure.api)
    listOf(":integrations:node-core", ":integrations:npc", ":integrations:portal").forEach {
        testImplementation(project(it)) {
            exclude(group = "com.google.guava")
            exclude(group = "io.grpc")
        }
    }
}
