// Code the Fabric and NeoForge mods share, compiled against Minecraft's own server classes, which carry Mojang's
// names since 26.1, through NeoForm (D-0261, D-0269).
plugins {
    id("ogcloud.kotlin-library")
    id("net.neoforged.moddev")
}

neoForge {
    neoFormVersion = catalogVersion("neoform")
    // Tests run the shared code against Minecraft's classes too.
    addModdingDependenciesTo(sourceSets["test"])
}

dependencies {
    // Both loaders ship Fabric's Mixin and apply the module's mixins at runtime.
    "compileOnly"(catalogLibrary("sponge-mixin"))
}

// Minecraft writes its log into the folder it runs in.
tasks.test {
    workingDir = temporaryDir
}
