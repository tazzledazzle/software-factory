plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(27)
}

application {
    mainClass.set("factory.MainKt")

    // OTel Java agent attached at worker startup via start-factory.sh.
    // The agent jar is downloaded once by the bootstrap script into build/agents/.
    applicationDefaultJvmArgs = listOf(
        "-Dotel.service.name=software-factory-worker",
        "-Dotel.exporter.otlp.endpoint=http://localhost:4317",
        "-Dotel.logs.exporter=otlp",
        "-Dotel.metrics.exporter=otlp",
    )
}

dependencies {
    implementation(libs.temporal.sdk)
    implementation(libs.temporal.kotlin)
    implementation(libs.otel.api)
    implementation(libs.otel.sdk.core)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.kotlin)
    implementation(libs.logback.classic)

    testImplementation(libs.temporal.testing)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // A hung workflow task retries forever; fail fast instead of blocking the build.
    systemProperty("junit.jupiter.execution.timeout.default", "60s")
}
