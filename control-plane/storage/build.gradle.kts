import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    id("ogcloud.spring-library")
    `java-test-fixtures`
}

// The list the agent's tests write.
sourceSets.test { resources.srcDir(rootDir.resolve("contracts/testdata")) }

dependencies {
    api(project(":control-plane:domain"))
    implementation(project(":contracts"))
    implementation(platform(libs.aws.sdk.bom))
    implementation("software.amazon.awssdk:s3")
    // Writes template archives (D-0274).
    implementation(libs.commons.compress)
    implementation("org.springframework.boot:spring-boot-autoconfigure")

    testImplementation(testFixtures(project(":control-plane:domain")))
    testImplementation("org.springframework.boot:spring-boot-test")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")

    testFixturesImplementation(project(":contracts"))
    testFixturesImplementation(platform(SpringBootPlugin.BOM_COORDINATES))
    testFixturesImplementation(platform(libs.aws.sdk.bom))
    testFixturesImplementation("software.amazon.awssdk:s3")
    testFixturesApi("org.springframework.boot:spring-boot-test")
    testFixturesApi("org.testcontainers:testcontainers")
}
