package factory.sandbox

import factory.support.ProcessResult
import java.io.File
import java.time.Duration

/**
 * Where the verifier's untrusted work happens. A patch's build scripts and tests are builder-authored code,
 * so running them is the dangerous step; this seam lets that step run on the host (dev, fast tests) or in a
 * locked-down container (see [DockerSandboxRunner]).
 *
 * Contract: a non-zero exit is a *verdict* (the patch failed), returned as a [ProcessResult].
 * Anything that stops the gate from running at all (no docker, image missing, timeout) must throw
 * [factory.support.ProcessFailure] so the activity fails loudly instead of blaming the patch.
 */
interface SandboxRunner {
    /** The project's own checks against [worktree]. */
    fun runChecks(worktree: File, timeout: Duration, onTick: () -> Unit): ProcessResult

    /** The holdout suite against commit [patchRef]. The holdout sources are never visible to [runChecks]. */
    fun runHoldout(worktree: File, patchRef: String, timeout: Duration, onTick: () -> Unit): ProcessResult
}
