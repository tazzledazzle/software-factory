# Testing Strategy Design — Software Factory

**Date:** 2026-12-11
**Status:** Awaiting approval

---

## Builder-check resolutions (pre-approval)

*Settled before handing over — noted here so you can verify these calls while reading.*

- **`app/` rename:** Directory and Gradle module renamed to `factory-core/` for consistency. `start-factory.sh`, `settings.gradle.kts`, and the `application` plugin's `mainClass` updated accordingly. *(User decision.)*
- **`CheckReport` schema:** Already defined in codebase — `data class CheckReport(val passed: Boolean, val failures: List<String>)`. Subprocess stdout lines map directly to `failures`. Contract is settled.
- **Coverage gate mechanism:** Source-scanning, not classpath reflection. A Gradle task reads `holdout/src/main/kotlin/holdout/criteria/` and asserts a matching file exists in `holdout/src/test/kotlin/holdout/criteria/`. No circular dependency risk.
- **`settings.gradle.kts`:** Already exists. Builder adds `include(":holdout")` and renames `:app` to `:factory-core`.

---

## Intent and why

The factory has two distinct testing surfaces that serve different goals:

1. **Factory correctness** — does the Temporal workflow wire activities together correctly, retry on failure, honour the approval gate, escalate cleanly? This governs Phase 2 readiness (stubs filled in).
2. **Dark-mode trust** — is the holdout suite itself correct? Can it detect a bad patch? This governs when the factory can run unattended.

A single test module could serve both, but the builder/verifier wall — the core trust mechanism of the dark factory — would then be a naming convention, not an enforced boundary. This design makes it structural.

---

## Goals

- Every workflow execution path has a deterministic test that runs in CI.
- Every activity method has a unit test with injected dependencies (no live Temporal, no live git).
- The holdout suite is independently testable: each acceptance criterion has a meta-test proving it can detect a known-bad patch.
- `./gradlew check` at the repo root is the single green/red gate for both modules.
- Clear "done" criteria exist for Phase 2 (stub fill-in) and "ready" criteria for dark mode.

## Non-goals

- Testing AI model output quality (non-deterministic; out of scope).
- Load or performance testing.
- Testing the Temporal SDK itself.

## Anti-goals

- Any test module that the builder activity can transitively import (defeats the wall).
- A holdout suite that only tests the happy path (makes it useless as a judge).

---

## Constraints

- JDK 26, Kotlin 2.5.0, Temporal SDK 1.26.1, Gradle 8.x.
- Design C (single machine) for now; all tests must run locally without a cluster.
- `TestWorkflowEnvironment` for workflow-layer tests (in-process Temporal, no dev server needed).

---

## Approaches considered

**A — Single module, tagged layers**
All tests in `factory-core/src/test`, split by JUnit tag. The wall is a convention — nothing in Gradle prevents an accidental import from leaking holdout sources into builder code. Rejected: too easy to violate; doesn't answer the dark-mode trust question.

**B — Two modules: `factory-core` + `holdout` (chosen)**
`factory-core` owns the workflow, activities, and their tests. `holdout` is a separate Gradle module. Neither has a compile dependency on the other. `VerifierActivitiesImpl` calls the holdout suite via subprocess (`./gradlew :holdout:check`), not via import. The wall is enforced by Gradle module boundaries.

**C — Three Gradle tasks, no new modules**
Familiar pyramid, but doesn't model the holdout suite as a first-class artifact. Rejected: doesn't address dark-mode trust.

---

## Design

### Module layout

```
software-factory/
├── factory-core/          ← renamed from app/
│   ├── build.gradle.kts   ← NO dependency on :holdout
│   └── src/
│       ├── main/kotlin/factory/...
│       └── test/kotlin/factory/
│           ├── workflow/      ← Temporal TestWorkflowEnvironment tests
│           ├── activities/    ← activity unit tests
│           └── integration/   ← @Tag("integration"), real Temporal dev server
└── holdout/
    ├── build.gradle.kts   ← NO dependency on :factory-core builder code
    └── src/
        ├── main/kotlin/holdout/
        │   ├── HoldoutRunner.kt       ← CLI entry point called by VerifierActivitiesImpl
        │   └── criteria/              ← one file per acceptance criterion
        └── test/kotlin/holdout/
            └── criteria/              ← meta-tests: each criterion tested against known-bad patches
```

### factory-core test layers

**Workflow tests** (`TestWorkflowEnvironment`, fast, in-process):

| Test | Verifies |
|---|---|
| Low-tier spec completes without signal | Happy path, no approval gate |
| High-tier spec blocks until `approve` signal | Signal delivery + durable wait |
| Approval timeout (24 h simulated) escalates | `Workflow.await` timeout branch |
| Max attempts (3) exhausted escalates | Retry loop exit |
| Teardown called even when verify fails | `finally` block in workflow |
| Teardown called even when workflow escalates | `finally` block in workflow |

**Activity unit tests** (no Temporal, dependencies injected):

Each `BuilderActivities` method gets a test with a fake `GitClient` and fake filesystem. Each test asserts the method's side effects (worktree path created, heartbeat sent, correct return value) and its failure modes (IOException → activity failure, not silent swallow).

`VerifierActivitiesImpl.runChecks` gets a test with a fake subprocess runner:
- Returns `CheckReport(passed=true)` when subprocess exits 0.
- Returns `CheckReport(passed=false, failures=[...])` when subprocess exits non-zero.
- Propagates subprocess stdout as failure messages.

**Integration tests** (`@Tag("integration")`, excluded from default `check`):

Run against `temporal server start-dev`. Require the dev server to be up. Cover the full loop from `WorkflowClient.start` to `WorkResult` with real activity impls. Run via `./gradlew :factory-core:integrationTest` only (not in CI default).

### holdout module

**HoldoutRunner** is a CLI (`fun main(args: Array<String>)`) that:
1. Reads a patch ref from argv.
2. Runs each `AcceptanceCriterion` against it.
3. Exits 0 if all pass, non-zero with failure lines on stdout if any fail.

`VerifierActivitiesImpl` calls it as `ProcessBuilder("./gradlew", ":holdout:run", "--args=$patch")`.

**AcceptanceCriterion interface:**

```kotlin
interface AcceptanceCriterion {
    val id: String
    fun evaluate(patchRef: String): CriterionResult
}
```

**Meta-tests** (one per criterion):

Each criterion ships with a `KnownBadPatch` fixture — a minimal patch that should fail that criterion and no other. The meta-test asserts:
- `criterion.evaluate(knownBadPatch).passed == false`
- `criterion.evaluate(knownGoodPatch).passed == true`

This proves the criterion is both sensitive (catches the failure it's designed for) and specific (doesn't fire spuriously on clean patches).

**Coverage gate:** `./gradlew :holdout:test` fails if any criterion lacks a meta-test. Implemented as a Gradle task that reflects over all `AcceptanceCriterion` implementations and asserts a corresponding test class exists.

### Gradle task wiring

```
./gradlew check                   → :factory-core:test + :holdout:test (default CI gate)
./gradlew :factory-core:test      → workflow + activity unit tests only
./gradlew :factory-core:integrationTest → requires live Temporal dev server
./gradlew :holdout:test           → meta-tests for all criteria
./gradlew :holdout:run            → runs the full holdout suite against a patch ref
```

### Done criteria for Phase 2 (stubs filled)

- `BuilderActivities` unit tests all pass against real git worktrees and a real (stubbed) model gateway.
- `VerifierActivitiesImpl.runChecks` subprocess integration test passes.
- At least one `AcceptanceCriterion` exists with a passing meta-test.
- `./gradlew check` is green.

### Ready for dark mode

- Every acceptance criterion used in production has a meta-test.
- The holdout coverage gate passes (no criterion without a meta-test).
- An integration test with a deliberately bad patch shows the workflow cycles (retries, feeds failures back) rather than passing.
- The deliberate-failure test is part of `./gradlew check`.

---

## What's left to the builder

- The concrete `AcceptanceCriterion` implementations (domain-specific; unknown until Phase 2 specs are written).
- The fake `GitClient` interface and its test double (straightforward; builder's call on the abstraction shape).
- Whether `HoldoutRunner` calls criteria in parallel or serial (builder's call; either works).
- Whether integration tests run in CI on a schedule or only locally (infrastructure decision outside this doc).
