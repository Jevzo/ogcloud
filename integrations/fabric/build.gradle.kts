plugins {
    id("ogcloud.mod")
    // Applied without a version: the settings plugin that declares its repositories put it on the classpath (D-0269).
    id("net.fabricmc.fabric-loom")
}

dependencies {
    minecraft(libs.minecraft)
    implementation(libs.fabric.loader) {
        version { strictly(imageLoaderVersion("fabric", libs.versions.minecraft.get())) }
    }
    // The runtime bundle carries both mods (D-0079).
    compileOnly(libs.fabric.api)
    compileOnly(libs.fabric.permissions.api)
}
