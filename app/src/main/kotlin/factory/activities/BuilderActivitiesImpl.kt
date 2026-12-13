package factory.activities

import factory.model.CheckReport
import factory.model.Sandbox
import factory.model.SpecRef
import factory.model.WorkResult
import io.temporal.activity.Activity
import org.slf4j.LoggerFactory
import java.util.UUID

class BuilderActivitiesImpl : BuilderActivities {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun provisionSandbox(spec: SpecRef): Sandbox {
        val id = UUID.randomUUID().toString().take(8)
        val path = "/tmp/factory-worktrees/${spec.id}-$id"
        log.info("[builder] provisioning sandbox at $path for spec=${spec.id}")
        // TODO: run `git worktree add $path` against spec.repoUrl
        Activity.getExecutionContext().heartbeat("sandbox provisioned")
        return Sandbox(id = id, worktreePath = path)
    }

    override fun implement(sandbox: Sandbox, spec: SpecRef): String {
        log.info("[builder] implementing spec=${spec.id} in sandbox=${sandbox.id}")
        // TODO: call model gateway with spec content; apply returned patch to worktree
        Activity.getExecutionContext().heartbeat("implement started")
        return "patch-${sandbox.id}-stub"
    }

    override fun feedback(sandbox: Sandbox, failures: List<String>) {
        log.info("[builder] feeding back ${failures.size} failure(s) to agent in sandbox=${sandbox.id}")
        failures.forEach { log.info("  failure: $it") }
        // TODO: append failures to the agent's conversation context and re-run
    }

    override fun openPullRequest(sandbox: Sandbox, patch: String, approvedBy: String?): WorkResult {
        val prUrl = "https://github.com/stub/repo/pull/0-${sandbox.id}"
        log.info("[builder] opening PR $prUrl  approvedBy=$approvedBy")
        // TODO: push worktree branch and call GitHub API
        return WorkResult.PullRequest(url = prUrl, approvedBy = approvedBy)
    }

    override fun teardownSandbox(sandbox: Sandbox) {
        log.info("[builder] tearing down sandbox=${sandbox.id} at ${sandbox.worktreePath}")
        // TODO: `git worktree remove --force $path`
    }
}
