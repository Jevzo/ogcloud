plugins {
    id("ogcloud.kotlin-library")
}

dependencies {
    // Platform-neutral: each platform sends the packets its own way (D-0136, D-0267).
    api(project(":integrations:node-core"))
    testImplementation(libs.adventure.api)
}
