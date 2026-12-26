plugins {
    id("ogcloud.kotlin-library")
}

// The gateway's copy of the permission rule in Go is tested against the same cases (D-0326).
sourceSets.test { resources.srcDir(rootDir.resolve("data-plane/gateway/testdata")) }

dependencies {
    // Only the component and legacy renderers use Adventure: the servers (on PandaSpigot the PacketEvents plugin)
    // provide it, and the API and the controller add it themselves (D-0202).
    compileOnly(libs.adventure.api)
    testImplementation(libs.adventure.api)
}
