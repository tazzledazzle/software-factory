package factory.activities

import factory.model.CheckReport
import factory.model.Sandbox
import factory.support.ProcessFailure
import factory.support.ProcessRunner
import factory.support.SystemProcessRunner
import factory.support.run
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Duration

/**
 * Runs on the verifier queue. Two gates, in order:
 *  1. `./gradlew check` inside the builder's worktree (the project's own tests).
 *  2. The holdout suite, run as a subprocess from [factoryRoot] (`:holdout:run`), never via import.
 *     The holdout sources live in the factory checkout, outside every sandbox, so the builder cannot read them.
 *
 * The sandbox is read from the local filesystem, so verifier and builder workers must share a host (Design C).
 */
class VerifierActivitiesImpl(
    private val runner: ProcessRunner = SystemProcessRunner(),
    private val factoryRoot: File = File(System.getenv("FACTORY_ROOT") ?: "."),
    private val checkTimeout: Duration = Duration.ofMinutes(4),
    private val holdoutTimeout: Duration = Duration.ofMinutes(4),
) : VerifierActivities {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun runChecks(sandbox: Sandbox, patch: String): CheckReport {
        log.info("[verifier] running checks on sandbox=${sandbox.id} patch=$patch")
        val worktree = File(sandbox.worktreePath).canonicalFile
        require(worktree.isDirectory) { "sandbox worktree missing: $worktree" }
        require(!worktree.startsWith(factoryRoot.canonicalFile.resolve("holdout"))) {
            "sandbox must not live inside the holdout module"
        }

        if (!File(worktree, "gradlew").canExecute()) {
            return CheckReport(false, listOf("sandbox has no executable ./gradlew; cannot run checks"))
        }

        // 1. The project's own checks.
        val check = exec(listOf("./gradlew", "check", "--console=plain"), worktree, emptyMap(), checkTimeout)
        if (!check.ok) {
            log.info("[verifier] ./gradlew check failed for sandbox=${sandbox.id}")
            return CheckReport(false, summarize("gradle check", check.output))
        }

        // 2. Holdout suite. Contract: exit 0 = pass; otherwise each `FAIL [id]: reason` stdout line is one failure.
        val holdout = exec(
            listOf("./gradlew", ":holdout:run", "--args=$patch", "--quiet", "--console=plain"),
            factoryRoot.canonicalFile,
            mapOf("FACTORY_SANDBOX_PATH" to worktree.path),
            holdoutTimeout,
        )
        if (!holdout.ok) {
            log.info("[verifier] holdout suite failed for sandbox=${sandbox.id}")
            // gradlew appends its own "What went wrong" boilerplate; keep only the runner's FAIL lines when present.
            val runnerLines = holdout.output.lines().filter { it.startsWith("FAIL [") }
            return CheckReport(false, if (runnerLines.isNotEmpty()) runnerLines else summarize("holdout", holdout.output))
        }

        return CheckReport(passed = true)
    }

    private fun exec(cmd: List<String>, dir: File, env: Map<String, String>, timeout: Duration) =
        try {
            runner.run(cmd, dir, env, timeout) { runCatching { io.temporal.activity.Activity.getExecutionContext().heartbeat("running") } }
        } catch (e: ProcessFailure) {
            // Could not run the gate at all: that is an infrastructure fault, not a failed patch.
            throw IllegalStateException("verifier could not run `${cmd.joinToString(" ")}`: ${e.message}", e)
        }

    /** Non-blank output lines, capped to the tail so a huge Gradle log does not blow up workflow history. */
    private fun summarize(prefix: String?, output: String): List<String> {
        val lines = output.lines().filter { it.isNotBlank() }.takeLast(MAX_FAILURE_LINES)
        val tagged = if (prefix == null) lines else lines.map { "$prefix: $it" }
        return tagged.ifEmpty { listOf("${prefix ?: "holdout"}: failed with no output") }
    }

    private companion object {
        const val MAX_FAILURE_LINES = 40
    }
}
