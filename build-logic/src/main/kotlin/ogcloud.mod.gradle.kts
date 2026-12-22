plugins {
    id("ogcloud.kotlin-library")
    id("com.gradleup.shadow")
}

// What a Fabric or NeoForge mod jar carries: node-core and the shared vanilla classes, never Minecraft's own libraries,
// which the loader's Gradle plugin puts on the other classpaths (D-0262).
val shade: Configuration by configurations.creating {
    // Minecraft brings Gson, and these only annotate.
    exclude(group = "com.google.code.gson")
    exclude(group = "com.google.code.findbugs")
    exclude(group = "com.google.errorprone")
    exclude(group = "com.google.j2objc")
    exclude(group = "com.google.android")
    exclude(group = "org.codehaus.mojo")
    exclude(group = "org.jspecify")
    exclude(group = "org.jetbrains", module = "annotations")
}

// Unlike plugins, mods share one class loader (Fabric) or one module layer (NeoForge) with Minecraft and every other mod,
// so nothing the jar carries may keep its own package.
private val shadedPackages =
    listOf(
        "io.grpc",
        "io.netty",
        "io.perfmark",
        "kotlin",
        "kotlinx",
        "net.kyori",
    )
private val shadedPrefix = "io.ogwars.cloud.shaded"

// Every mod carries the shared vanilla classes, node-core, the NPC hub and Adventure; the loader brings the rest.
dependencies {
    add("compileOnly", project(":integrations:vanilla"))
    add("compileOnly", project(":integrations:node-core")) { exclude(group = "com.google.guava") }
    add(shade.name, project(":integrations:vanilla")) { isTransitive = false }
    add(shade.name, project(":integrations:node-core"))
    add(shade.name, project(":integrations:npc")) { isTransitive = false }
    add(shade.name, catalogLibrary("adventure-api"))
}

tasks.shadowJar {
    configurations = listOf(shade)
    mergeServiceFiles()
    // Shadow drops duplicate entries before merging unless told otherwise, which lost gRPC's DNS name resolver.
    filesMatching("META-INF/services/**") { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    shadedPackages.forEach { relocate(it, "$shadedPrefix.$it") }
    // Guava, protobuf and Google's common protos, but not Gson, which stays Minecraft's.
    relocate("com.google", "$shadedPrefix.com.google") { exclude("com.google.gson.**") }
    renameGrpcNatives(shadedPrefix)
    // NeoForge loads mods as Java modules: a carried library's module descriptor would name the jar wrongly.
    exclude("module-info.class", "META-INF/versions/*/module-info.class")
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

tasks.processResources {
    // Loaders parse a mod's version, and NeoForge refuses Gradle's "unspecified": builds outside a release carry the
    // version git keeps (D-0197).
    val modVersion = project.version.toString().takeUnless { it == Project.DEFAULT_VERSION } ?: "0.0.0-dev"
    inputs.property("version", modVersion)
    filesMatching(listOf("fabric.mod.json", "META-INF/neoforge.mods.toml")) { expand("version" to modVersion) }
}
