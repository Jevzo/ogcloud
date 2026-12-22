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

tasks.shadowJar {
    configurations = listOf(shade)
    mergeServiceFiles()
    // Shadow drops duplicate entries before merging unless told otherwise, which lost gRPC's DNS name resolver.
    filesMatching("META-INF/services/**") { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    shadedPackages.forEach { relocate(it, "$shadedPrefix.$it") }
    // Guava, protobuf and Google's common protos, but not Gson, which stays Minecraft's.
    relocate("com.google", "$shadedPrefix.com.google") { exclude("com.google.gson.**") }
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
