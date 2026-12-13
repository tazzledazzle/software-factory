package factory.sandbox

import factory.support.ProcessResult
import factory.support.ProcessRunner
import factory.support.SystemProcessRunner
import factory.support.run
import java.io.File
import java.time.Duration

/**
 * Runs the gates directly on the host, as the verifier did before containers.
 * NOT isolated: builder-authored build scripts run with this user's filesystem and network access.
 * Fine for local development and for tests; use [DockerSandboxRunner] for anything else.
 */
class HostSandboxRunner(
    private val runner: ProcessRunner = SystemProcessRunner(),
    private val factoryRoot: File = File("."),
) : SandboxRunner {

    override fun runChecks(worktree: File, timeout: Duration, onTick: () -> Unit): ProcessResult {
        if (!File(worktree, "gradlew").canExecute()) {
            return ProcessResult(1, "sandbox has no executable ./gradlew; cannot run checks")
        }
        return runner.run("./gradlew", "check", "--console=plain", dir = worktree, timeout = timeout, onTick = onTick)
    }

    override fun runHoldout(worktree: File, patchRef: String, timeout: Duration, onTick: () -> Unit): ProcessResult =
        runner.run(
            "./gradlew", ":holdout:run", "--args=$patchRef", "--quiet", "--console=plain",
            dir = factoryRoot.canonicalFile,
            env = mapOf("FACTORY_SANDBOX_PATH" to worktree.path),
            timeout = timeout,
            onTick = onTick,
        )
}
