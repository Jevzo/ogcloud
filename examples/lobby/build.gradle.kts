plugins {
    id("ogcloud.mc-plugin")
}

description = "An example for Paper: a lobby with menus, cosmetics, rewards and a map nobody can change"

dependencies {
    // The Network plugin brings its API along, and the connections to the database.
    implementation(project(":examples:core")) { isTransitive = false }
    compileOnly(project(":examples:api"))
    compileOnly(project(":integrations:sdk"))
    compileOnly(libs.paper.api)
    testImplementation(testFixtures(project(":examples:core")))
    testImplementation(libs.paper.api)
    testImplementation(libs.mockbukkit)
}
