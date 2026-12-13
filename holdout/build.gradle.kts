plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(27) }

application {
    mainClass.set("holdout.HoldoutRunnerKt")
}

dependencies {
    implementation(libs.logback.classic)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }

val checkCriteriaHaveTests by tasks.registering {
    description = "Fails if any AcceptanceCriterion source file lacks a matching test file."
    val criteriaDir = layout.projectDirectory.dir("src/main/kotlin/holdout/criteria")
    val testCriteriaDir = layout.projectDirectory.dir("src/test/kotlin/holdout/criteria")
    doLast {
        val criteriaFiles = criteriaDir.asFile.listFiles()
            ?.filter { it.extension == "kt" } ?: emptyList()
        criteriaFiles.forEach { src ->
            val testFile = testCriteriaDir.asFile.resolve(src.name.replace(".kt", "Test.kt"))
            require(testFile.exists()) {
                "Coverage gate: ${src.name} has no matching test at ${testFile.path}"
            }
        }
    }
}

tasks.named("check") { dependsOn(checkCriteriaHaveTests) }
