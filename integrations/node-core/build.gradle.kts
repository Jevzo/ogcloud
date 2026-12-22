plugins {
    id("ogcloud.kotlin-library")
}

dependencies {
    api(project(":integrations:sdk"))
    api(project(":integrations:node-client"))
    // In-game texts are tag texts (D-0200); the servers provide Adventure, which the plugins render with.
    api(project(":contracts:text"))
    // The BungeeGuard check reads the forwarded profile with the platform's own Gson (D-0065, D-0261).
    compileOnly(libs.gson)
    testImplementation(libs.gson)
    testImplementation(libs.adventure.api)
    testImplementation(libs.grpc.inprocess)
}
