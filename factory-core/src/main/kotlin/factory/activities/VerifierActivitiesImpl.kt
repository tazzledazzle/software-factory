package factory.activities

import factory.model.CheckReport
import factory.model.Sandbox
import factory.sandbox.HostSandboxRunner
import factory.sandbox.SandboxRunner
import factory.support.ProcessFailure
import factory.support.ProcessResult
import factory.support.ProcessRunner
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Duration

/**
 * Runs on the verifier queue. Two gates, in order, each executed through a [SandboxRunner]:
 *  1. The project's own checks against the builder's worktree.
 *  2. The holdout suite, which lives outside every sandbox and is never reachable from gate 1.
 *
 * With the Docker runner each gate is a separate throwaway container; with the host runner they are plain
 * subprocesses (development only: builder-authored build scripts then run with this user's privileges).
 * The sandbox is read from the local filesystem, so builder and verifier must share the worktree path.
 */
class VerifierActivitiesImpl(
    private val factoryRoot: File = File(System.getenv("FACTORY_ROOT") ?: "."),
    // The default must follow factoryRoot: the host runner finds ./gradlew :holdout:run relative to it.
    private val sandboxRunner: SandboxRunner = HostSandboxRunner(factoryRoot = factoryRoot),
    private val checkTimeout: Duration = Duration.ofMinutes(4),
    private val holdoutTimeout: Duration = Duration.ofMinutes(4),
) : VerifierActivities {

    /** Host-mode convenience used by tests: gates run as subprocesses through [runner]. */
    constructor(
        runner: ProcessRunner,
        factoryRoot: File,
        checkTimeout: Duration = Duration.ofMinutes(4),
        holdoutTimeout: Duration = Duration.ofMinutes(4),
    ) : this(factoryRoot, HostSandboxRunner(runner, factoryRoot), checkTimeout, holdoutTimeout)

    private val log = LoggerFactory.getLogger(javaClass)

    override fun runChecks(sandbox: Sandbox, patch: String): CheckReport {
        log.info("[verifier] running checks on sandbox=${sandbox.id} patch=$patch")
        val worktree = File(sandbox.worktreePath).canonicalFile
        require(worktree.isDirectory) { "sandbox worktree missing: $worktree" }
        require(!worktree.startsWith(factoryRoot.canonicalFile.resolve("holdout"))) {
            "sandbox must not live inside the holdout module"
        }

        // 1. The project's own checks.
        val check = gate("project checks") { sandboxRunner.runChecks(worktree, checkTimeout, heartbeat) }
        if (!check.ok) {
            log.info("[verifier] project checks failed for sandbox=${sandbox.id}")
            return CheckReport(false, summarize("gradle check", check.output))
        }

        // 2. Holdout suite. Contract: exit 0 = pass; otherwise each `FAIL [id]: reason` stdout line is one failure.
        val holdout = gate("holdout suite") { sandboxRunner.runHoldout(worktree, patch, holdoutTimeout, heartbeat) }
        if (!holdout.ok) {
            log.info("[verifier] holdout suite failed for sandbox=${sandbox.id}")
            // The tool may append its own noise (e.g. gradle's "What went wrong"); keep only the runner's FAIL lines.
            val runnerLines = holdout.output.lines().filter { it.startsWith("FAIL [") }
            return CheckReport(false, if (runnerLines.isNotEmpty()) runnerLines else summarize("holdout", holdout.output))
        }

        return CheckReport(passed = true)
    }

    private val heartbeat: () -> Unit = {
        runCatching { io.temporal.activity.Activity.getExecutionContext().heartbeat("running") }
    }

    private fun gate(name: String, block: () -> ProcessResult): ProcessResult =
        try {
            block()
        } catch (e: ProcessFailure) {
            // Could not run the gate at all: an infrastructure fault, not a failed patch.
            throw IllegalStateException("verifier could not run the $name: ${e.message}", e)
        }

    /** Non-blank output lines, capped to the tail so a huge log does not blow up workflow history. */
    private fun summarize(prefix: String, output: String): List<String> {
        val lines = output.lines().filter { it.isNotBlank() }.takeLast(MAX_FAILURE_LINES).map { "$prefix: $it" }
        return lines.ifEmpty { listOf("$prefix: failed with no output") }
    }

    private companion object {
        const val MAX_FAILURE_LINES = 40
    }
}
