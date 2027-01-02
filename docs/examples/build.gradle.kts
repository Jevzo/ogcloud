plugins {
    id("ogcloud.kotlin-library")
}

description = "The code the plugin pages of the docs show, compiled so that it stays true"

val velocityVersion = imageServerVersion("velocity")

dependencies {
    compileOnly(project(":integrations:sdk"))
    compileOnly(project(":examples:api"))
    compileOnly(libs.paper.api)
    compileOnly(libs.velocity.api) { version { strictly(velocityVersion) } }
}
