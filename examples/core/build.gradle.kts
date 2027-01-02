import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    id("ogcloud.kotlin-library")
    `java-test-fixtures`
}

description = "What the example plugins share: their rules, their database and what their servers tell each other"

dependencies {
    api(project(":examples:api"))
    // Servers and proxies have a logger of their own, and a second SLF4J beside it would have none to write to.
    implementation(libs.hikari) { exclude(group = "org.slf4j") }
    implementation(libs.postgresql)
    // Paper and Velocity both bring these along; OgCloud's own plugin provides the SDK.
    compileOnly(project(":integrations:sdk"))
    compileOnly(libs.adventure.minimessage)
    compileOnly(libs.adventure.gson)
    compileOnly(libs.gson)
    testImplementation(project(":integrations:sdk"))
    testImplementation(libs.adventure.minimessage)
    testImplementation(libs.adventure.gson)
    testImplementation(libs.gson)

    // A PostgreSQL for the tests of every plugin here, and a network of servers that exists in memory.
    testFixturesImplementation(platform(SpringBootPlugin.BOM_COORDINATES))
    testFixturesImplementation("org.testcontainers:testcontainers-postgresql")
    testFixturesImplementation(libs.postgresql)
    testFixturesApi(project(":integrations:sdk"))
}
