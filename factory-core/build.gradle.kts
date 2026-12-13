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
    // Integration tests run real git, Gradle and workers; they have their own task below.
    useJUnitPlatform { excludeTags("integration") }
    // A hung workflow task retries forever; fail fast instead of blocking the build.
    systemProperty("junit.jupiter.execution.timeout.default", "60s")
}

// Full-loop proof on a single machine (Design C): real git worktrees, real `./gradlew check`,
// real `:holdout:run`, real Temporal workers; only the model is scripted. No network key needed.
val integrationTest by tasks.registering(Test::class) {
    description = "Runs the @Tag(\"integration\") full-loop tests."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("integration") }
    systemProperty("junit.jupiter.execution.timeout.default", "10m")
    systemProperty("factory.root", rootProject.projectDir.absolutePath)
    shouldRunAfter(tasks.test)
    testLogging { events("passed", "failed", "skipped") }
}

// ./gradlew :factory-core:runStarter --args="<repoUrl> <specPath> [LOW|MEDIUM|HIGH]"
tasks.register<JavaExec>("runStarter") {
    group = "application"
    description = "Starts one TaskWorkflow against a running worker (see scripts/start-factory.sh)."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("factory.StarterKt")
}
