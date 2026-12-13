package factory.activities

import factory.model.CheckReport
import factory.model.Sandbox
import io.temporal.activity.ActivityInterface
import io.temporal.activity.ActivityMethod

@ActivityInterface
interface VerifierActivities {
    /** Runs `./gradlew check` plus the holdout suite. Builder never sees holdout sources. */
    @ActivityMethod fun runChecks(sandbox: Sandbox, patch: String): CheckReport
}
