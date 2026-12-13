package factory.workflow

import factory.activities.BuilderActivities
import factory.activities.VerifierActivities
import factory.model.RiskTier
import factory.model.SpecRef
import factory.model.WorkResult
import io.temporal.activity.ActivityOptions
import io.temporal.common.RetryOptions
import io.temporal.workflow.Workflow
import java.time.Duration

private const val MAX_ATTEMPTS = 3

class TaskWorkflowImpl : TaskWorkflow {

    private var approvedBy: String? = null

    private val builder = Workflow.newActivityStub(
        BuilderActivities::class.java,
        ActivityOptions.newBuilder()
            .setTaskQueue(BUILDER_QUEUE)
            .setStartToCloseTimeout(Duration.ofMinutes(10))
            .setHeartbeatTimeout(Duration.ofSeconds(30))
            .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(2).build())
            .build(),
    )

    private val verifier = Workflow.newActivityStub(
        VerifierActivities::class.java,
        ActivityOptions.newBuilder()
            .setTaskQueue(VERIFIER_QUEUE)
            .setStartToCloseTimeout(Duration.ofMinutes(5))
            .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build())
            .build(),
    )

    override fun run(spec: SpecRef): WorkResult {
        val sandbox = builder.provisionSandbox(spec)
        try {
            repeat(MAX_ATTEMPTS) { attempt ->
                val patch = builder.implement(sandbox, spec)
                val report = verifier.runChecks(sandbox, patch)

                if (report.passed) {
                    if (spec.riskTier >= RiskTier.HIGH) {
                        // Durable wait — survives worker restarts; signal delivers to history.
                        Workflow.await(Duration.ofHours(24)) { approvedBy != null }
                        if (approvedBy == null) {
                            return WorkResult.Escalated(spec, "approval timeout after attempt ${attempt + 1}")
                        }
                    }
                    return builder.openPullRequest(sandbox, patch, approvedBy)
                }

                if (attempt < MAX_ATTEMPTS - 1) {
                    builder.feedback(sandbox, report.failures)
                }
            }
            return WorkResult.Escalated(spec, "max attempts ($MAX_ATTEMPTS) exhausted")
        } finally {
            builder.teardownSandbox(sandbox)
        }
    }

    override fun approve(by: String) {
        approvedBy = by
    }

    companion object {
        const val BUILDER_QUEUE  = "builder"
        const val VERIFIER_QUEUE = "verifier"
        const val TASK_QUEUE     = "factory"
    }
}
