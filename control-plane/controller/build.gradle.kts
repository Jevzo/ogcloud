plugins {
    id("ogcloud.control-plane-service")
}

// Committed output of `mise run gen` (contracts/pod-labels.yaml), checked for drift.
sourceSets {
    main {
        kotlin.srcDir("src/generated/kotlin")
    }
}

dependencies {
    implementation(libs.fabric8.kubernetes.client)
    // Renders the load balancer's server-list texts (D-0202); legacy text's nearest colours come from Adventure.
    implementation(project(":contracts:text"))
    implementation(libs.adventure.api)
    // Writes the templates built from modpacks (D-0274).
    implementation(libs.commons.compress)
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.springframework.boot:spring-boot-starter-grpc-server")
    // Its key manager reads renewed certificates; the starter brings it at runtime.
    implementation("io.grpc:grpc-util")

    testImplementation("org.testcontainers:testcontainers-k3s")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("io.grpc:grpc-netty")
    testImplementation("io.grpc:grpc-services")
}
