plugins {
    id("ogcloud.mc-plugin")
}

val velocityVersion = imageServerVersion("velocity")

dependencies {
    implementation(project(":integrations:node-core"))
    // Velocity and ViaVersion are on the proxy at runtime (ViaVersion through the runtime bundle, D-0079).
    compileOnly(libs.velocity.api) { version { strictly(velocityVersion) } }
    compileOnly(libs.viaversion.api)
    testImplementation(libs.velocity.api) { version { strictly(velocityVersion) } }
}
