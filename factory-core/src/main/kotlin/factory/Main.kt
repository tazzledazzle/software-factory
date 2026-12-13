package factory

import factory.activities.BuilderActivitiesImpl
import factory.activities.VerifierActivitiesImpl
import factory.config.SandboxMode
import factory.config.WorkerConfig
import factory.git.CliGitClient
import factory.gateway.AnthropicModelGateway
import factory.sandbox.DockerSandboxConfig
import factory.sandbox.DockerSandboxRunner
import factory.sandbox.HostSandboxRunner
import factory.support.SystemProcessRunner
import factory.workflow.TaskWorkflowImpl
import io.temporal.client.WorkflowClient
import io.temporal.worker.WorkerFactory
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("factory.Main")

/**
 * Starts the workers selected by FACTORY_ROLE (builder | verifier | all; default all for local dev).
 * In containers each role runs in its own image, so the verifier never holds the model key and the builder
 * never holds the holdout suite or the ability to launch sandboxes. See [WorkerConfig] for the environment.
 */
fun main() {
    val cfg = WorkerConfig.from()
    val service = WorkerConfig.temporalService()
    val client  = WorkflowClient.newInstance(service, FactoryDataConverter.clientOptions())
    val factory = WorkerFactory.newInstance(client)

    if (cfg.runsBuilder) {
        // Builder worker: owns provisioning, implementation, PR creation, and hosts the workflow itself.
        val builderWorker = factory.newWorker(TaskWorkflowImpl.BUILDER_QUEUE)
        builderWorker.registerWorkflowImplementationTypes(TaskWorkflowImpl::class.java)
        builderWorker.registerActivitiesImplementations(
            BuilderActivitiesImpl(
                git = CliGitClient(SystemProcessRunner(), cfg.mirrorRoot),
                model = AnthropicModelGateway.fromEnv(),
                worktreeRoot = cfg.worktreeRoot,
            ),
        )
    }

    if (cfg.runsVerifier) {
        // Verifier worker: a separate queue, so builder activities can never be scheduled onto it.
        val sandbox = when (cfg.sandbox) {
            SandboxMode.DOCKER -> DockerSandboxRunner(DockerSandboxConfig.fromEnv())
            SandboxMode.HOST -> HostSandboxRunner(factoryRoot = cfg.factoryRoot).also {
                log.warn("FACTORY_SANDBOX=host: builder-authored build scripts run directly on this machine. Development only.")
            }
        }
        factory.newWorker(TaskWorkflowImpl.VERIFIER_QUEUE)
            .registerActivitiesImplementations(VerifierActivitiesImpl(factoryRoot = cfg.factoryRoot, sandboxRunner = sandbox))
    }

    factory.start()
    log.info("Workers started: role=${cfg.role.name.lowercase()} sandbox=${cfg.sandbox.name.lowercase()} " +
        "queues=${listOfNotNull(TaskWorkflowImpl.BUILDER_QUEUE.takeIf { cfg.runsBuilder }, TaskWorkflowImpl.VERIFIER_QUEUE.takeIf { cfg.runsVerifier })}")

    Runtime.getRuntime().addShutdownHook(Thread {
        log.info("Shutting down worker factory…")
        factory.shutdown()
    })
}
