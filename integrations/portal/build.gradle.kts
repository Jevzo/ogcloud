plugins {
    id("ogcloud.kotlin-library")
}

dependencies {
    // Platform-neutral like the NPCs: each platform draws the blocks and reports clicks and moves (D-0361).
    api(project(":integrations:node-core"))
}
