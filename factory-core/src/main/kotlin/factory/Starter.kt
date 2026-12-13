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

/**
 * One-shot starter for local dev. Run after `./scripts/start-factory.sh` is up.
 * Pass `--approve` to send an approve signal to an already-running workflow.
 */
fun main(args: Array<String>) {
    val service = WorkflowServiceStubs.newLocalServiceStubs()
    val client  = WorkflowClient.newInstance(service, FactoryDataConverter.clientOptions())

    val workflowId = "task-demo-001"

    if (args.contains("--approve")) {
        val stub = client.newWorkflowStub(TaskWorkflow::class.java, workflowId)
        stub.approve("human-operator")
        log.info("Sent approve signal to $workflowId")
        return
    }

    val spec = SpecRef(
        id       = workflowId,
        repoUrl  = "https://github.com/example/repo",
        specPath = "specs/demo.md",
        riskTier = RiskTier.LOW,
    )

    val stub = client.newWorkflowStub(
        TaskWorkflow::class.java,
        WorkflowOptions.newBuilder()
            .setTaskQueue(TaskWorkflowImpl.BUILDER_QUEUE)
            .setWorkflowId(workflowId)
            .build(),
    )

    log.info("Starting workflow $workflowId …")
    val result = stub.run(spec)
    log.info("Workflow completed: $result")
}
