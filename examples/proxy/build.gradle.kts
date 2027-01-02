plugins {
    id("ogcloud.mc-plugin")
}

description = "An example for Velocity: friends, parties, private chats, coins and stats on any number of proxies"

val velocityVersion = imageServerVersion("velocity")

dependencies {
    implementation(project(":examples:core"))
    // OgCloud's own plugin and Velocity are there already.
    compileOnly(project(":integrations:sdk"))
    compileOnly(libs.velocity.api) { version { strictly(velocityVersion) } }
    testImplementation(testFixtures(project(":examples:core")))
    testImplementation(libs.velocity.api) { version { strictly(velocityVersion) } }
}
