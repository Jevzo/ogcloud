plugins {
    id("ogcloud.mc-plugin")
}

description = "An example for Paper: gives game plugins coins, stats, friends and parties"

dependencies {
    implementation(project(":examples:core"))
    // OgCloud's own plugin and Paper are there already.
    compileOnly(project(":integrations:sdk"))
    compileOnly(libs.paper.api)
    testImplementation(testFixtures(project(":examples:core")))
    testImplementation(libs.paper.api)
}
