# Testing Strategy Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Establish two-module test infrastructure — `factory-core` (workflow + activity correctness) and `holdout` (acceptance criteria with meta-tests) — with `./gradlew check` as the single green/red gate.

**Architecture:** `app/` is renamed to `factory-core/` for consistency. A new sibling `holdout/` module owns the `AcceptanceCriterion` interface, `HoldoutRunner` CLI, and coverage gate. Neither module has a compile dependency on the other; `VerifierActivitiesImpl` calls `holdout` via subprocess only.

**Tech Stack:** Kotlin 2.5.0, JDK 26, Temporal SDK 1.26.1, `temporal-testing` for in-process workflow tests, JUnit 5, Gradle 9.9.3.

**Spec:** `docs/superpowers/specs/2026-12-11-testing-strategy-design.md`

## Global Constraints

- JDK toolchain: 26 (set via `kotlin { jvmToolchain(26) }`)
- Kotlin version: 2.5.0 (from `gradle/libs.versions.toml`)
- Temporal SDK version: 1.26.1
- `holdout/build.gradle.kts` must NOT declare a compile dependency on `:factory-core`
- `factory-core/build.gradle.kts` must NOT declare a compile dependency on `:holdout`
- `./gradlew check` at the repo root must run both modules' test tasks
- Integration tests tagged `@Tag("integration")` are excluded from the default `test` task

## Review Focus

- **Teardown on timeout escalation:** when `Workflow.await` times out the 24-h window, `teardownSandbox` must still be called (the `finally` block runs). Test uses simulated time.
- **ProcessRunner injection seam:** `VerifierActivitiesImpl` must accept a `ProcessRunner` so unit tests never fork a real subprocess; the production path uses a `RealProcessRunner` that calls `ProcessBuilder`.
- **Coverage gate vs empty criteria dir:** when `holdout/src/main/kotlin/holdout/criteria/` is empty, the coverage gate task must pass (nothing to cover), not fail on a missing-class assertion.
- **HoldoutRunner exit code contract:** `HoldoutRunner.main` must exit 0 when all criteria pass and non-zero when any fail — `VerifierActivitiesImpl` reads only the exit code, not the object graph.
- **Workflow retry loop return semantics:** `repeat` in Kotlin is an inline function, so `return` inside it exits `run()`, not just the lambda. Tests for escalation paths must confirm the workflow does not loop past the first passing check.

---

## File Map

**Rename / move**
- `app/` → `factory-core/` (git mv; all internal source paths unchanged)

**Modify**
- `settings.gradle.kts` — rename `:app` to `:factory-core`, add `include("holdout")`
- `factory-core/build.gradle.kts` — add `integrationTest` source set; exclude `@Tag("integration")` from `test`
- `factory-core/src/main/kotlin/factory/activities/VerifierActivitiesImpl.kt` — inject `ProcessRunner`
- `scripts/start-factory.sh` — update `app/` path refs to `factory-core/`

**Create in factory-core**
- `factory-core/src/main/kotlin/factory/activities/ProcessRunner.kt` — interface + `RealProcessRunner`
- `factory-core/src/test/kotlin/factory/workflow/FakeActivities.kt` — configurable test doubles for builder + verifier
- `factory-core/src/test/kotlin/factory/workflow/TaskWorkflowTest.kt` — moved from root test package, expanded to 6 cases
- `factory-core/src/test/kotlin/factory/activities/VerifierActivitiesImplTest.kt` — 3 unit tests

**Create holdout module**
- `holdout/build.gradle.kts`
- `holdout/src/main/kotlin/holdout/CriterionResult.kt`
- `holdout/src/main/kotlin/holdout/AcceptanceCriterion.kt`
- `holdout/src/main/kotlin/holdout/HoldoutRunner.kt`
- `holdout/src/test/kotlin/holdout/HoldoutRunnerTest.kt`

---

### Task 1: Rename `app/` to `factory-core/`

**Files:**
- Rename: `app/` → `factory-core/`
- Modify: `settings.gradle.kts`
- Modify: `scripts/start-factory.sh`

**Interfaces:**
- Produces: Gradle module `:factory-core` with the same source tree previously at `:app`

- [ ] **Step 1: git-move the directory**

```bash
git mv app factory-core
```

- [ ] **Step 2: Update settings.gradle.kts**

Replace `include("app")` with:
```kotlin
include("factory-core")
include("holdout")
```

- [ ] **Step 3: Update start-factory.sh agent jar path**

The script references `$ROOT/app/build/agents`. Change `AGENTS_DIR` assignment to:
```bash
AGENTS_DIR="$ROOT/factory-core/build/agents"
```

- [ ] **Step 4: Verify compilation**

```bash
./gradlew :factory-core:compileKotlin
```
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: Verify existing tests still pass**

```bash
./gradlew :factory-core:test
```
Expected: 2 tests pass (the two pre-existing workflow tests)

- [ ] **Step 6: Commit**

```bash
git add -A
git commit -m "refactor: rename app module to factory-core"
```

---

### Task 2: Expand workflow tests to full 6-case suite

**Files:**
- Create: `factory-core/src/test/kotlin/factory/workflow/FakeActivities.kt`
- Create: `factory-core/src/test/kotlin/factory/workflow/TaskWorkflowTest.kt`  
  *(replaces the existing `factory-core/src/test/kotlin/factory/TaskWorkflowTest.kt` — delete the old file)*

**Interfaces:**
- Consumes: `TaskWorkflowImpl`, `TaskWorkflow`, `SpecRef`, `RiskTier`, `WorkResult`, `Sandbox`, `CheckReport` from `factory.*`
- Produces: `FakeBuilderActivities(passBehavior, failAfterAttempt?)`, `FakeVerifierActivities(passOnAttempt)`

- [ ] **Step 1: Delete the old test file**

```bash
git rm factory-core/src/test/kotlin/factory/TaskWorkflowTest.kt
```

- [ ] **Step 2: Write FakeActivities.kt**

File: `factory-core/src/test/kotlin/factory/workflow/FakeActivities.kt`, package `factory.workflow`.

`FakeBuilderActivities` implements `BuilderActivities`. Constructor takes `shouldFailOnImplement: Boolean = false`. `provisionSandbox` returns `Sandbox("fake-id", "/tmp/fake")`. `implement` throws `RuntimeException("fake-implement-failure")` if `shouldFailOnImplement`, else returns `"fake-patch"`. `feedback`, `openPullRequest`, `teardownSandbox` record call counts in `var teardownCallCount: Int = 0` and `var feedbackCallCount: Int = 0`. `openPullRequest` returns `WorkResult.PullRequest("https://stub/pr/1", approvedBy)`.

`FakeVerifierActivities` implements `VerifierActivities`. Constructor takes `passOnAttempt: Int = 0` (pass on the Nth call, 0-indexed). Tracks `var callCount: Int = 0`. `runChecks` returns `CheckReport(passed = callCount++ == passOnAttempt, failures = listOf("fake-failure"))`.

- [ ] **Step 3: Write the failing tests for the 4 missing cases**

File: `factory-core/src/test/kotlin/factory/workflow/TaskWorkflowTest.kt`, package `factory.workflow`.

Keep the existing 2 tests (low-tier happy path, high-tier approve signal). Add:

```kotlin
@Test
fun `approval timeout escalates`() {
    // register FakeBuilderActivities(shouldFailOnImplement=false), FakeVerifierActivities(passOnAttempt=0)
    // start HIGH-tier workflow async
    // testEnv.sleep(Duration.ofHours(25))   // past the 24-h window
    // result = getResult(WorkResult::class.java)
    assertInstanceOf(WorkResult.Escalated::class.java, result)
    assertTrue((result as WorkResult.Escalated).reason.contains("approval timeout"))
}

@Test
fun `max attempts exhausted escalates`() {
    // register FakeVerifierActivities(passOnAttempt=99)  // never passes
    // run LOW-tier spec synchronously
    assertInstanceOf(WorkResult.Escalated::class.java, result)
    assertTrue((result as WorkResult.Escalated).reason.contains("max attempts"))
}

@Test
fun `teardown called when verify fails every attempt`() {
    // register FakeVerifierActivities(passOnAttempt=99)
    // FakeBuilderActivities fake = FakeBuilderActivities()
    // run LOW-tier spec
    assertEquals(1, fake.teardownCallCount)
}

@Test
fun `teardown called when approval times out`() {
    // register FakeBuilderActivities, FakeVerifierActivities(passOnAttempt=0)
    // start HIGH-tier async, sleep 25 h
    // getResult
    assertEquals(1, fake.teardownCallCount)
}
```

- [ ] **Step 4: Run tests to verify 4 new cases fail (2 existing pass)**

```bash
./gradlew :factory-core:test
```
Expected: 4 failures, 2 passes

- [ ] **Step 5: Adjust test setup**

Each test that uses fake activities needs its own `TestWorkflowEnvironment` with the right fake registered. Use `@BeforeEach` / `@AfterEach` per test, or use JUnit 5 nested classes to scope setUp variations. Register `FakeBuilderActivities` and `FakeVerifierActivities` on both worker queues (`BUILDER_QUEUE` and `VERIFIER_QUEUE`); `TaskWorkflowImpl` reads from both. The workflow class is always registered on `BUILDER_QUEUE`.

- [ ] **Step 6: Run tests to verify all 6 pass**

```bash
./gradlew :factory-core:test
```
Expected: 6 tests pass

- [ ] **Step 7: Commit**

```bash
git add factory-core/src/test/
git commit -m "test: expand workflow test suite to 6 cases"
```

---

### Task 3: Extract ProcessRunner + add VerifierActivitiesImpl unit tests

**Files:**
- Create: `factory-core/src/main/kotlin/factory/activities/ProcessRunner.kt`
- Modify: `factory-core/src/main/kotlin/factory/activities/VerifierActivitiesImpl.kt`
- Create: `factory-core/src/test/kotlin/factory/activities/VerifierActivitiesImplTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  // factory.activities.ProcessRunner
  interface ProcessRunner {
      fun run(vararg command: String): ProcessResult
  }
  data class ProcessResult(val exitCode: Int, val stdout: String)
  class RealProcessRunner : ProcessRunner
  ```
- Produces: `VerifierActivitiesImpl(runner: ProcessRunner = RealProcessRunner())`

- [ ] **Step 1: Write failing tests**

File: `factory-core/src/test/kotlin/factory/activities/VerifierActivitiesImplTest.kt`, package `factory.activities`.

```kotlin
@Test
fun `runChecks returns passed=true when subprocess exits 0`() {
    val fake = FakeProcessRunner(exitCode = 0, stdout = "")
    val impl = VerifierActivitiesImpl(fake)
    val report = impl.runChecks(Sandbox("s1", "/tmp/s1"), "patch-1")
    assertTrue(report.passed)
    assertTrue(report.failures.isEmpty())
}

@Test
fun `runChecks returns passed=false when subprocess exits non-zero`() {
    val fake = FakeProcessRunner(exitCode = 1, stdout = "line1\nline2")
    val impl = VerifierActivitiesImpl(fake)
    val report = impl.runChecks(Sandbox("s1", "/tmp/s1"), "patch-1")
    assertFalse(report.passed)
    assertEquals(listOf("line1", "line2"), report.failures)
}

@Test
fun `runChecks passes patch ref as argument to subprocess`() {
    val fake = FakeProcessRunner(exitCode = 0, stdout = "")
    VerifierActivitiesImpl(fake).runChecks(Sandbox("s1", "/tmp/s1"), "my-patch-ref")
    assertTrue(fake.lastArgs.contains("my-patch-ref"))
}
```

`FakeProcessRunner` is a test-only class in this file: `class FakeProcessRunner(val exitCode: Int, val stdout: String) : ProcessRunner { var lastArgs: List<String> = emptyList(); override fun run(vararg command: String): ProcessResult { lastArgs = command.toList(); return ProcessResult(exitCode, stdout) } }`.

- [ ] **Step 2: Run tests to verify they fail**

```bash
./gradlew :factory-core:test --tests "factory.activities.VerifierActivitiesImplTest"
```
Expected: compilation error (ProcessRunner does not exist yet)

- [ ] **Step 3: Create ProcessRunner.kt**

File: `factory-core/src/main/kotlin/factory/activities/ProcessRunner.kt`, package `factory.activities`.

```kotlin
interface ProcessRunner {
    fun run(vararg command: String): ProcessResult
}

data class ProcessResult(val exitCode: Int, val stdout: String)

class RealProcessRunner : ProcessRunner {
    override fun run(vararg command: String): ProcessResult {
        val proc = ProcessBuilder(*command).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        return ProcessResult(code, output)
    }
}
```

- [ ] **Step 4: Update VerifierActivitiesImpl to accept ProcessRunner**

Modify `factory-core/src/main/kotlin/factory/activities/VerifierActivitiesImpl.kt`.

Change class signature to `class VerifierActivitiesImpl(private val runner: ProcessRunner = RealProcessRunner()) : VerifierActivities`.

Replace the stub body of `runChecks` with:
```kotlin
val result = runner.run("./gradlew", ":holdout:run", "--args=$patch")
val failures = if (result.exitCode != 0)
    result.stdout.lines().filter { it.isNotBlank() }
else emptyList()
return CheckReport(passed = result.exitCode == 0, failures = failures)
```

- [ ] **Step 5: Run tests to verify 3 new tests pass**

```bash
./gradlew :factory-core:test
```
Expected: all 9 tests pass (6 workflow + 3 activity)

- [ ] **Step 6: Commit**

```bash
git add factory-core/src/main/kotlin/factory/activities/ \
        factory-core/src/test/kotlin/factory/activities/
git commit -m "test: extract ProcessRunner seam and add VerifierActivitiesImpl unit tests"
```

---

### Task 4: Scaffold holdout module

**Files:**
- Create: `holdout/build.gradle.kts`
- Create: `holdout/src/main/kotlin/holdout/CriterionResult.kt`
- Create: `holdout/src/main/kotlin/holdout/AcceptanceCriterion.kt`
- Create: `holdout/src/main/kotlin/holdout/HoldoutRunner.kt`

**Interfaces:**
- Produces:
  ```kotlin
  // holdout.CriterionResult
  sealed class CriterionResult {
      data class Pass(val criterionId: String) : CriterionResult()
      data class Fail(val criterionId: String, val reason: String) : CriterionResult()
  }

  // holdout.AcceptanceCriterion
  interface AcceptanceCriterion {
      val id: String
      fun evaluate(patchRef: String): CriterionResult
  }

  // holdout.HoldoutRunner — CLI entry point
  // main(args): exits 0 if all registered criteria pass, 1 otherwise
  // args[0] = patch ref passed through to each criterion
  ```

- [ ] **Step 1: Create holdout/build.gradle.kts**

```kotlin
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(26) }

application {
    mainClass.set("holdout.HoldoutRunnerKt")
}

dependencies {
    implementation(libs.logback.classic)
    testImplementation(libs.junit.jupiter)
}

tasks.test { useJUnitPlatform() }
```

No dependency on `:factory-core`.

- [ ] **Step 2: Create CriterionResult.kt**

File: `holdout/src/main/kotlin/holdout/CriterionResult.kt`, package `holdout`.

Sealed class as defined in Interfaces above.

- [ ] **Step 3: Create AcceptanceCriterion.kt**

File: `holdout/src/main/kotlin/holdout/AcceptanceCriterion.kt`, package `holdout`.

Interface as defined in Interfaces above.

- [ ] **Step 4: Create HoldoutRunner.kt**

File: `holdout/src/main/kotlin/holdout/HoldoutRunner.kt`, package `holdout`.

```kotlin
val CRITERIA: List<AcceptanceCriterion> = listOf(
    // populated as criteria are added in Phase 2
)

fun main(args: Array<String>) {
    val patchRef = args.firstOrNull() ?: error("Usage: HoldoutRunner <patchRef>")
    val results = CRITERIA.map { it.evaluate(patchRef) }
    val failures = results.filterIsInstance<CriterionResult.Fail>()
    failures.forEach { println("FAIL [${it.criterionId}]: ${it.reason}") }
    if (failures.isNotEmpty()) kotlin.system.exitProcess(1)
}
```

- [ ] **Step 5: Verify holdout module compiles**

```bash
./gradlew :holdout:compileKotlin
```
Expected: BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

```bash
git add holdout/
git commit -m "feat: scaffold holdout module with AcceptanceCriterion interface and HoldoutRunner"
```

---

### Task 5: Holdout meta-test infrastructure and coverage gate

**Files:**
- Create: `holdout/src/test/kotlin/holdout/HoldoutRunnerTest.kt`
- Modify: `holdout/build.gradle.kts` — add coverage gate task

**Interfaces:**
- Consumes: `HoldoutRunner.CRITERIA`, `AcceptanceCriterion`, `CriterionResult`

- [ ] **Step 1: Write HoldoutRunnerTest.kt**

File: `holdout/src/test/kotlin/holdout/HoldoutRunnerTest.kt`, package `holdout`.

```kotlin
@Test
fun `main exits cleanly when CRITERIA is empty`() {
    // override CRITERIA to emptyList for this test, or verify that
    // main("stub-patch") returns without calling exitProcess when no failures
    // Use a SecurityManager override or refactor main to return a Boolean
    // Builder's call: extract runAll(criteria, patchRef): List<CriterionResult>
    // and test that directly instead of main()
}

@Test
fun `runAll returns Pass for a criterion that passes`() {
    val alwaysPass = object : AcceptanceCriterion {
        override val id = "always-pass"
        override fun evaluate(patchRef: String) = CriterionResult.Pass(id)
    }
    val results = runAll(listOf(alwaysPass), "any-patch")
    assertEquals(1, results.size)
    assertInstanceOf(CriterionResult.Pass::class.java, results[0])
}

@Test
fun `runAll returns Fail for a criterion that fails`() {
    val alwaysFail = object : AcceptanceCriterion {
        override val id = "always-fail"
        override fun evaluate(patchRef: String) = CriterionResult.Fail(id, "deliberate")
    }
    val results = runAll(listOf(alwaysFail), "any-patch")
    assertInstanceOf(CriterionResult.Fail::class.java, results[0])
    assertEquals("deliberate", (results[0] as CriterionResult.Fail).reason)
}
```

Extract `fun runAll(criteria: List<AcceptanceCriterion>, patchRef: String): List<CriterionResult>` as a top-level function in `HoldoutRunner.kt` so it is testable without forking a process.

- [ ] **Step 2: Run tests to verify they fail**

```bash
./gradlew :holdout:test
```
Expected: compilation error (`runAll` not defined yet)

- [ ] **Step 3: Extract runAll into HoldoutRunner.kt**

Add to `HoldoutRunner.kt`:
```kotlin
fun runAll(criteria: List<AcceptanceCriterion>, patchRef: String): List<CriterionResult> =
    criteria.map { it.evaluate(patchRef) }
```

Update `main` to call `runAll(CRITERIA, patchRef)`.

- [ ] **Step 4: Run tests to verify they pass**

```bash
./gradlew :holdout:test
```
Expected: 3 tests pass

- [ ] **Step 5: Add coverage gate task to holdout/build.gradle.kts**

Add after the existing `tasks.test` block:

```kotlin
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
```

- [ ] **Step 6: Verify coverage gate passes when criteria dir is empty**

```bash
./gradlew :holdout:check
```
Expected: BUILD SUCCESSFUL (no files in criteria dir, nothing to check)

- [ ] **Step 7: Verify root check runs both modules**

```bash
./gradlew check
```
Expected: BUILD SUCCESSFUL, all 9 factory-core tests + 3 holdout tests pass

- [ ] **Step 8: Commit**

```bash
git add holdout/
git commit -m "test: add holdout meta-test infrastructure and coverage gate"
```
