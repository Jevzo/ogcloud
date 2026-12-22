plugins {
    id("ogcloud.mod")
    // Applied without a version: the settings plugin that declares its repositories put it on the classpath (D-0269).
    id("net.neoforged.moddev")
}

neoForge {
    version = imageLoaderVersion("neoforge", libs.versions.minecraft.get())
    addModdingDependenciesTo(sourceSets["test"])
}

dependencies {
    // The tests check the permission handler without a server, so gRPC and its Guava stay off the classpath.
    testImplementation(project(":integrations:vanilla"))
    testImplementation(project(":integrations:node-core")) {
        exclude(group = "com.google.guava")
        exclude(group = "io.grpc")
    }
}
