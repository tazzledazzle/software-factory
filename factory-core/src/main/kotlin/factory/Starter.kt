package factory

import factory.model.RiskTier
import factory.model.SpecRef
import factory.workflow.TaskWorkflow
import factory.workflow.TaskWorkflowImpl
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowOptions
import io.temporal.serviceclient.WorkflowServiceStubs
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("factory.Starter")

private const val USAGE = """
Usage (run after ./scripts/start-factory.sh is up):
  runStarter --args="<repoUrl> <specPath> [LOW|MEDIUM|HIGH]"   start a workflow and wait for the result
  runStarter --args="--approve <workflowId> [approver]"        approve a waiting HIGH-tier workflow
"""

/** repoUrl may be any URL or local path `git clone` accepts; specPath is relative to the repo root. */
fun main(args: Array<String>) {
    val service = WorkflowServiceStubs.newLocalServiceStubs()
    val client  = WorkflowClient.newInstance(service, FactoryDataConverter.clientOptions())

    if (args.firstOrNull() == "--approve") {
        val workflowId = args.getOrNull(1) ?: run { println(USAGE); return }
        client.newWorkflowStub(TaskWorkflow::class.java, workflowId).approve(args.getOrNull(2) ?: "human-operator")
        log.info("Sent approve signal to $workflowId")
        return
    }

    if (args.size < 2) { println(USAGE); return }
    val tier = args.getOrNull(2)?.let { RiskTier.valueOf(it.uppercase()) } ?: RiskTier.LOW
    val workflowId = "task-${System.currentTimeMillis()}"
    val spec = SpecRef(id = workflowId, repoUrl = args[0], specPath = args[1], riskTier = tier)

    val stub = client.newWorkflowStub(
        TaskWorkflow::class.java,
        WorkflowOptions.newBuilder()
            .setTaskQueue(TaskWorkflowImpl.BUILDER_QUEUE)
            .setWorkflowId(workflowId)
            .build(),
    )

    log.info("Starting workflow $workflowId (tier=$tier) …")
    if (tier >= RiskTier.HIGH) {
        log.info("HIGH tier: after checks pass it waits for:  runStarter --args=\"--approve $workflowId\"")
    }
    val result = stub.run(spec)
    log.info("Workflow completed: $result")
}
