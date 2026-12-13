package factory

import factory.activities.BuilderActivities
import factory.activities.VerifierActivities
import factory.model.CheckReport
import factory.model.Sandbox
import factory.model.SpecRef
import factory.model.WorkResult

/** Deterministic no-I/O activities for workflow-layer tests. */
class StubBuilderActivities : BuilderActivities {
    override fun provisionSandbox(spec: SpecRef) = Sandbox("stub", "/tmp/stub-${spec.id}")
    override fun implement(sandbox: Sandbox, spec: SpecRef) = "patch-${sandbox.id}-stub"
    override fun feedback(sandbox: Sandbox, failures: List<String>) = Unit
    override fun openPullRequest(sandbox: Sandbox, patch: String, approvedBy: String?): WorkResult =
        WorkResult.PullRequest("https://github.com/tazzledazzle/stub-repo-example/pull/0-${sandbox.id}", approvedBy)
    override fun teardownSandbox(sandbox: Sandbox) = Unit
}

class StubVerifierActivities : VerifierActivities {
    override fun runChecks(sandbox: Sandbox, patch: String) = CheckReport(passed = true)
}
