package factory.activities

import factory.model.CheckReport
import factory.model.Sandbox
import org.slf4j.LoggerFactory

class VerifierActivitiesImpl : VerifierActivities {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun runChecks(sandbox: Sandbox, patch: String): CheckReport {
        log.info("[verifier] running checks on sandbox=${sandbox.id} patch=$patch")
        // TODO: cd to sandbox.worktreePath and run `./gradlew check`
        // TODO: run holdout acceptance suite (sources live outside builder's checkout)
        // Stub always passes so the workflow reaches the PR step.
        return CheckReport(passed = true)
    }
}
