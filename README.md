# Software Factory

A repeatable delivery system where AI agents do planning, coding, testing and review, and humans own intent, constraints and approval. Work goes in as a ticket, spec or incident signal; verified, releasable changes come out.

> **Status: early / pre-alpha.** The orchestration loop and the verification gates exist and are unit-tested, but the system has **not** been run end to end against a real model or a real target repository. See [Current status](#current-status) for exactly what works and what does not.

## Table of contents

- [Why it exists](#why-it-exists)
- [How it works](#how-it-works)
- [Architecture](#architecture)
- [Current status](#current-status)
- [Getting started](#getting-started)
- [Configuration](#configuration)
- [Testing](#testing)
- [Project layout](#project-layout)
- [Roadmap and known gaps](#roadmap-and-known-gaps)
- [Contributing](#contributing)
- [Security](#security)
- [License](#license)

## Why it exists

Coding agents got fast, but the SDLC around them didn't. Review queues, flaky CI and ticket handoffs become the bottleneck once code generation is cheap. The factory automates the loop around the agent (isolate, build, verify, gate, ship) and keeps a human in control of intent and approval.

### Light vs dark factory

- **Light:** humans review each PR. This is where most teams are today, and where this project starts.
- **Dark:** agents run from request to production with minimal human gates. The builder/verifier wall is the key trust mechanism, and the project will not go dark until the holdout suite is strong (see the ADRs tracked in beads).

## How it works

Each work item is one Temporal workflow (`TaskWorkflow`). It takes a `SpecRef` (repo URL, spec path, risk tier) and returns a `WorkResult`:

```
SpecRef
  │
  ▼
provisionSandbox ──► git worktree on a fresh branch (builder queue)
  │
  ▼  repeat up to 3 attempts
implement ─────────► model writes a unified diff; PatchGuard vets it; git apply; commit (builder queue)
  │
  ▼
runChecks ─────────► ./gradlew check in the worktree, then the holdout suite (verifier queue)
  │
  ├─ failed ──► feedback() records failures for the next attempt
  │
  └─ passed ──► risk tier HIGH? wait up to 24h for an `approve` signal
                  │
                  ▼
              openPullRequest ──► WorkResult.PullRequest
  │
  ▼ (attempts exhausted or approval timeout)
WorkResult.Escalated
  │
  ▼ always
teardownSandbox ───► git worktree remove
```

**The builder/verifier wall.** Builder and verifier activities run on separate Temporal task queues (`builder`, `verifier`). The builder's checkout and prompt context never include the holdout suite, and the builder may not modify it (`PatchGuard`, plus `ProtectedPathsCriterion` as defence in depth). The verifier calls the holdout suite as a subprocess (`./gradlew :holdout:run`), never by importing it; the two Gradle modules do not depend on each other.

## Architecture

| Layer | Component | Status |
|---|---|---|
| Intake and spec | Temporal starter; spec is a versioned file in the target repo | Starter is a dev stub; no webhook or schedule intake |
| Orchestrator | Temporal workflow per work item, one activity per step | Implemented |
| Sandboxed execution | git worktrees (per-task, per-branch); check and holdout gates in throwaway containers | Implemented (Docker); see [Container isolation](#container-isolation-what-it-does-and-does-not-protect) for the limits |
| Verification harness | `./gradlew check` plus the `holdout` module | Implemented; only one holdout criterion |
| Policy and approval gates | Temporal signal for HIGH-tier specs | Implemented; signal is unauthenticated |
| Trace and audit | OpenTelemetry Java agent plus Collector | Wired; no factory-specific spans yet |
| Model gateway | `ModelGateway` interface; Anthropic Messages API client | Implemented; never exercised against a real model |

### Factory trust zones and channels

![Factory trust zones and channels: Temporal is the only message bus, the trusted zone has one egress (the Attester), builder code runs only in disposable lanes with no keys, and approvals and retraining sit behind human gates.](docs/images/factory-trust-zones-and-channels.png)

*Target trust model.* Temporal is the only message bus, and the trusted zone has one egress: the Attester. Builder code runs only in disposable lanes with no keys. Approvals and retraining sit behind human gates. One invariant: the verdict path never reads the trace store or any span attribute, because span content is written by agents.

This diagram is the design the project is heading toward, not what exists today. How the current code maps to it:

| Diagram element | Today |
|---|---|
| Temporal as the only bus; separate builder and verifier queues | Implemented (queues are separate; both workers still share one JVM) |
| Holdouts denied to the builder | Yes in container mode: holdout exists only in its own image, never mounted into the check sandbox or builder; plus `PatchGuard` and `ProtectedPathsCriterion` |
| Disposable lanes with no keys, scratch and per-task Gradle cache | Partly: the check and holdout gates run in no-network, key-less throwaway containers with scratch tmpfs; no per-task cache scope or trusted cache yet |
| Attester and Judge (signed evidence, judge reads attested evidence only) | Not implemented; `runChecks` returns an unsigned `CheckReport` |
| Trusted cache, authenticated ingress, hash-pinned specs | Not implemented |
| OTel Collector and trace store | Collector wired; no factory-specific spans; the verdict path does not read traces |
| Policy rules (OPA halt signals) | Not implemented |
| Human gates: approval | Implemented as an unauthenticated Temporal signal |
| Human gates: audits and retraining intake | Not implemented |

### Deployment designs

| | A: K8s light | B: K8s dark | C: Single box | D: VM fleet |
|---|---|---|---|---|
| Isolation | Good | Strongest | Weakest | Moderate |
| Ops burden | Medium | High | Lowest | Low-medium |
| Scales out | Yes, auto | Yes, auto | No | Manually |
| Best for | Team rollout | Low-risk repos at scale | Proving the loop | Mac/Linux build farms |

The project currently runs as **Design C** (single machine). Builder and verifier must share a filesystem today.

## Current status

### Implemented

- Temporal workflow with a bounded retry loop, durable human-approval wait for HIGH-tier specs, escalation, and guaranteed teardown on the normal path.
- **`provisionSandbox`:** mirror-clones the repo, then `git worktree add -b factory/<spec>-<id>`. Heartbeats during long clones.
- **`implement`:** builds a prompt from the spec and a budgeted repo snapshot (excluding `holdout/`), calls the model, extracts the fenced diff, rejects diffs touching `holdout/`, `.git/`, `.beads/` or paths outside the tree, applies it with `git apply`, commits, and returns the commit SHA. Heartbeats while waiting on the model.
- **`feedback`:** persists failures beside the worktree so the next `implement` includes them in its prompt.
- **`runChecks`:** `./gradlew check` in the worktree, then `:holdout:run` against the commit; failure output is capped and mapped to `CheckReport.failures`.
- **`holdout` module:** `AcceptanceCriterion` / `CriterionResult` / `HoldoutRunner` CLI with a documented exit-code and `FAIL [id]: reason` output contract; a Gradle gate that fails the build if any criterion lacks a meta-test; one criterion, `ProtectedPathsCriterion`.
- A Kotlin-aware Temporal data converter and polymorphic JSON typing for `WorkResult` (both were silent workflow-hanging failures before).
- Unit tests for every piece above (40 tests), plus a six-case full-loop integration suite with a scripted model (see [Testing](#testing)).
- **Single-machine operation (Design C):** `scripts/start-factory.sh` starts the Temporal dev server, collector and workers; `runStarter` starts and approves workflows.

### Not yet implemented

- **Real pull requests.** `openPullRequest` is still a stub that returns a fake URL.
- **Real-model verification.** The loop is proven end to end with a scripted model; the Anthropic client and the real `implement` path have never made a live call.
- **Behavioural holdout criteria.** Today a patch that touches no protected path passes the holdout stage.
- **A hardened sandbox launcher.** The verifier reaches Docker through a filtered proxy that can still stop containers and create privileged ones (`0s7.14`). Host mode (the default outside compose) still runs patch code unsandboxed.
- **Idempotent activities and cancellation-safe teardown.**
- **Authenticated, patch-bound approvals.**
- **Agentic implementation** (reading files, running tests); generation is currently one prompt, one diff.
- **Cost and runaway controls**, workflow versioning, spec provenance checks, janitor for leaked branches and worktrees, custom telemetry.
- **Multi-host operation** (Kubernetes designs A and B).

Every item above is tracked as a bead; see [Roadmap and known gaps](#roadmap-and-known-gaps).

## Getting started

### Prerequisites

- JDK 27 (the Gradle toolchain is pinned to 27)
- [Temporal CLI](https://docs.temporal.io/cli) (`brew install temporal`)
- `git`
- Optional: an OpenTelemetry Collector (`brew install opentelemetry-collector`) for traces
- An Anthropic API key, only when running the real model path

Gradle 9.9.3 is provided by the wrapper (`./gradlew`).

### Run in containers (recommended)

One container per layer, with the dangerous step isolated. Needs Docker with Compose.

```bash
export ANTHROPIC_API_KEY=...                       # only the builder container receives it
./scripts/factory-compose.sh build                 # builder, verifier, and the two throwaway sandbox images
./scripts/factory-compose.sh up -d                 # Temporal, collector, docker-proxy, builder, verifier

# Start a workflow from the host. The repo must live where the builder container can see it
# (under .factory-data/ is mounted at the same path in the containers):
TEMPORAL_ADDRESS=localhost:7233 ./gradlew :factory-core:runStarter \
  --args="$PWD/.factory-data/repos/my-repo specs/feature.md LOW"
```

UI: <http://localhost:8233>. If a host `temporal server start-dev` already owns those ports, set `FACTORY_TEMPORAL_PORT` / `FACTORY_TEMPORAL_UI_PORT` / `FACTORY_OTLP_PORT` before `up`.

| Container | Role | Holds | Can reach |
|---|---|---|---|
| `temporal`, `otel-collector` | message bus, traces | nothing sensitive | each other, workers |
| `builder` | provision, call the model, apply patches | model API key, git credentials | internet (model API, git remotes); **no** Docker, **no** holdout |
| `verifier` | decides pass/fail | nothing secret; data dir **read-only** | Temporal, a filtered Docker API; **no** model key, **no** holdout |
| `docker-proxy` | filtered Docker API | the Docker socket | verifier only (internal network) |
| `sandbox-check` (per run) | runs the patch's `gradle check` | the worktree only | **nothing**: no network, read-only root, non-root, no capabilities, CPU/memory/pid limits |
| `sandbox-holdout` (per run) | runs the holdout suite | the worktree **read-only**; holdout lives only in this image | nothing |

The check sandbox uses the Gradle baked into its image (`gradle check --offline`) because the wrapper would need the network to download a distribution. Projects with external dependencies need them available offline: mount a pre-warmed Gradle cache with `FACTORY_SANDBOX_GRADLE_RO_CACHE` (mounted read-only; not yet exercised end to end), or consciously open the sandbox network with `FACTORY_SANDBOX_NETWORK`.

#### Container isolation: what it does and does not protect

- **Protects:** builder-authored build scripts and tests run with no network, no host files except the worktree, no capabilities, and no way to see the holdout suite. Verified by `DockerSandboxIntegrationTest`: a hostile build that tries to read host files, read the holdout source, reach the network and write outside the workspace is blocked, while the same build run on the host escapes (control test).
- **Does not protect:** the verifier talks to Docker through `docker-proxy`, which filters endpoints but not parameters. Verified from inside the verifier container: it can stop other containers and create privileged ones. Anyone who compromises the *verifier JVM* (trusted code; it never runs builder code) controls the Docker host. Fine for a dev machine, not for dark mode. Tracked in `software-factory-0s7.14`.
- The check and holdout gates share a worktree directory, not a container, and the builder and verifier containers share the data directory (verifier read-only). Passing a commit SHA and checking out fresh (`software-factory-rgl.1`) would remove that sharing.

### Run the worker locally (no containers)

```bash
export ANTHROPIC_API_KEY=...        # required for implement()
./scripts/start-factory.sh          # Temporal dev server (UI on :8233), OTel Collector, worker
```

### Start a workflow

```bash
./gradlew :factory-core:runStarter --args="<repoUrl> <specPath> [LOW|MEDIUM|HIGH]"
./gradlew :factory-core:runStarter --args="--approve <workflowId>"   # releases a waiting HIGH-tier run
```

`repoUrl` is anything `git clone` accepts, including a local path. `specPath` is relative to the repo root. The workflow ID is printed on start. Watch progress in the Temporal UI at <http://localhost:8233>.

### Writing a spec

A spec is a Markdown file in the target repository, referenced by `SpecRef.specPath`. See [`approved/SPEC.md`](approved/SPEC.md) for a minimal example.

## Configuration

| Variable | Used by | Purpose | Default |
|---|---|---|---|
| `ANTHROPIC_API_KEY` | builder worker | Model API key (read on first use) | none; `implement` fails without it |
| `ANTHROPIC_BASE_URL` | builder worker | Route through an internal model gateway | `https://api.anthropic.com` |
| `FACTORY_MODEL` | builder worker | Model ID | `claude-sonnet-5-5` |
| `FACTORY_ROOT` | verifier worker | Factory checkout containing `holdout/` and `gradlew` | current directory |
| `FACTORY_SANDBOX_PATH` | holdout CLI | Set by the verifier; the worktree under test | set automatically |

Working directories: mirrors in `/tmp/factory-repos`, worktrees in `/tmp/factory-worktrees`.

## Testing

```bash
./gradlew check                          # everything fast: factory-core + holdout (no integration tests)
./gradlew :factory-core:test             # workflow, activity and converter tests (no network, no live Temporal)
./gradlew :holdout:test                  # criterion meta-tests
./gradlew :factory-core:integrationTest  # full-loop + container-isolation proofs (needs git; Docker + built images for the container cases; no API key)
```

### Full-loop proof (Design C)

`FullLoopIntegrationTest` runs the whole loop on one machine with everything real except the model: real git worktrees, real `./gradlew check` inside the sandbox, real `./gradlew :holdout:run`, and real builder and verifier workers on separate Temporal queues. The model is a scripted `ModelGateway` that replays canned diffs against a tiny sample Gradle repo (`SampleRepo`) that starts in a deliberately failing state. Cases:

1. Happy path: a correct patch passes both gates and yields a pull request.
2. Bad patch then good: the real Gradle failure text reaches the next prompt and the second attempt passes.
3. Exhaustion: three useless patches escalate, and the sandbox is torn down.
4. Holdout wall: a patch that plants a file under `holdout/` is refused before it touches the sandbox.
5. Defence in depth: a committed patch that slipped past the builder guard is rejected by the holdout gate.
6. HIGH tier: the workflow waits for `approve`, then the PR carries the approver.

`DockerSandboxIntegrationTest` and two extra `FullLoopIntegrationTest` cases run the same loop with the verifier in throwaway containers, and prove a hostile build is contained (they skip, not fail, when Docker or the images are missing; build them with `./scripts/factory-compose.sh build`).

This proves the loop is wired correctly. It does not prove model quality: no real model is called (see the smoke-test bead), and the pull request is still a stub.

- Workflow tests use Temporal's in-process `TestWorkflowEnvironment` with stub activities.
- Builder tests use real git against a temporary local repository and a fake `ModelGateway`.
- Verifier tests use a fake `ProcessRunner`.
- Each holdout criterion must have a meta-test proving it rejects a known-bad patch and accepts a known-good one; `./gradlew check` fails otherwise.
- Tests have a 60-second default timeout, because a broken Temporal payload otherwise retries forever and hangs the build.

Design rationale: [`docs/superpowers/specs/2026-12-11-testing-strategy-design.md`](docs/superpowers/specs/2026-12-11-testing-strategy-design.md).

## Project layout

```
software-factory/
├── factory-core/        workflow, activities, models, Temporal wiring (no dependency on :holdout)
│   └── src/{main,test}/kotlin/factory/
│       ├── workflow/    TaskWorkflow + implementation
│       ├── activities/  Builder/Verifier activities, PatchGuard, RepoContext
│       ├── git/         GitClient (CLI implementation)
│       ├── gateway/     ModelGateway + Anthropic client
│       ├── support/     ProcessRunner
│       └── model/       SpecRef, Sandbox, CheckReport, WorkResult
├── holdout/             acceptance criteria + runner (no dependency on :factory-core)
├── approved/            example approved spec
├── docker/              Dockerfiles: builder, verifier, sandbox-check, sandbox-holdout
├── docker-compose.yml   one container per layer
├── docs/superpowers/    design specs and plans
├── scripts/             start-factory.sh
├── otel-collector-config.yaml
└── app/                 stale pre-rename copy of factory-core (not built; slated for removal)
```

## Roadmap and known gaps

Work is tracked with [beads](https://github.com/gastownhall/beads) (`bd`), not in this file:

```bash
bd ready                       # what can be worked on now
bd list --parent software-factory-0s7
bd show <id>
```

Highest-priority gaps: verifier isolation, behavioural holdout criteria, idempotent activities, real pull requests, and the end-to-end run. The project is not ready for dark mode until the holdout suite is strong and the deliberately-bad-patch cycle test is part of `./gradlew check`.

## Contributing

1. Pick or file a bead (`bd ready`, `bd create`); claim it with `bd update <id> --claim`.
2. Keep `./gradlew check` green. New activities take their collaborators (git, model, process runner) as constructor parameters so they can be unit-tested with fakes.
3. New holdout criteria must ship with a meta-test (known-bad and known-good fixtures).
4. Anything that crosses a Temporal boundary must round-trip through JSON; add it to `FactoryDataConverterTest`.
5. Do not give `factory-core` a dependency on `:holdout` or the reverse. The Gradle module boundary is the wall.

See `AGENTS.md` for the agent workflow used in this repository.

## Security

The factory executes model-written code. Use the container stack (`./scripts/factory-compose.sh`) rather than host mode, and until the sandbox launcher lands (`0s7.14`) **do not run it against repositories or on machines you do not control**, and do not give the worker credentials beyond what the task needs. Report vulnerabilities privately to the maintainer rather than in a public issue.

## License

No license has been chosen yet. Until one is added, all rights are reserved.
