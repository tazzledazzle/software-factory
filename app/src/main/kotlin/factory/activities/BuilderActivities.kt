package factory.activities

import factory.model.CheckReport
import factory.model.Sandbox
import factory.model.SpecRef
import factory.model.WorkResult
import io.temporal.activity.ActivityInterface
import io.temporal.activity.ActivityMethod

@ActivityInterface
interface BuilderActivities {
    @ActivityMethod fun provisionSandbox(spec: SpecRef): Sandbox
    @ActivityMethod fun implement(sandbox: Sandbox, spec: SpecRef): String   // returns patch ref
    @ActivityMethod fun feedback(sandbox: Sandbox, failures: List<String>)
    @ActivityMethod fun openPullRequest(sandbox: Sandbox, patch: String, approvedBy: String?): WorkResult
    @ActivityMethod fun teardownSandbox(sandbox: Sandbox)
}
