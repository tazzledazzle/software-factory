package factory

import factory.activities.BuilderActivitiesImpl
import factory.activities.VerifierActivitiesImpl
import factory.workflow.TaskWorkflowImpl
import io.temporal.client.WorkflowClient
import io.temporal.serviceclient.WorkflowServiceStubs
import io.temporal.worker.WorkerFactory
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("factory.Main")

fun main() {
    val service = WorkflowServiceStubs.newLocalServiceStubs()
    val client  = WorkflowClient.newInstance(service, FactoryDataConverter.clientOptions())
    val factory = WorkerFactory.newInstance(client)

    // Builder worker: owns provisioning, implementation, PR creation.
    val builderWorker = factory.newWorker(TaskWorkflowImpl.BUILDER_QUEUE)
    builderWorker.registerWorkflowImplementationTypes(TaskWorkflowImpl::class.java)
    builderWorker.registerActivitiesImplementations(BuilderActivitiesImpl())

    // Verifier worker: separate queue — builder activities cannot reach this worker.
    val verifierWorker = factory.newWorker(TaskWorkflowImpl.VERIFIER_QUEUE)
    verifierWorker.registerActivitiesImplementations(VerifierActivitiesImpl())

    factory.start()
    log.info("Workers started. Listening on queues: ${TaskWorkflowImpl.BUILDER_QUEUE}, ${TaskWorkflowImpl.VERIFIER_QUEUE}")
    log.info("Send a workflow via Starter.kt or the Temporal CLI.")

    Runtime.getRuntime().addShutdownHook(Thread {
        log.info("Shutting down worker factory…")
        factory.shutdown()
    })
}
