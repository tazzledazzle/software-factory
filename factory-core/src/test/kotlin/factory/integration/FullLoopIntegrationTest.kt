package factory.integration

import factory.FactoryDataConverter
import factory.activities.BuilderActivitiesImpl
import factory.activities.VerifierActivitiesImpl
import factory.git.CliGitClient
import factory.model.RiskTier
import factory.model.SpecRef
import factory.model.WorkResult
import factory.sandbox.DockerSandboxConfig
import factory.sandbox.DockerSandboxRunner
import factory.sandbox.HostSandboxRunner
import factory.sandbox.SandboxRunner
import factory.support.SystemProcessRunner
import factory.workflow.TaskWorkflow
import factory.workflow.TaskWorkflowImpl
import io.temporal.client.WorkflowClient
import io.temporal.client.WorkflowException
import io.temporal.client.WorkflowOptions
import io.temporal.testing.TestEnvironmentOptions
import io.temporal.testing.TestWorkflowEnvironment
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Design C full-loop proof: everything real except the model.
 *
 *   real git worktrees · real `./gradlew check` in the sandbox · real `./gradlew :holdout:run`
 *   · real Temporal workflow with separate builder/verifier workers · scripted ModelGateway
 *
 * Run with `./gradlew :factory-core:integrationTest`. Needs `git`, and Gradle's distribution available
 * (the same one the factory build already uses). No API key.
 */
@Tag("integration")
class FullLoopIntegrationTest {

    @TempDir lateinit var tmp: File

    private val factoryRoot = File(System.getProperty("factory.root") ?: error("run via :factory-core:integrationTest")).canonicalFile
    private lateinit var origin: File
    private lateinit var worktrees: File
    private lateinit var env: TestWorkflowEnvironment

    @BeforeEach
    fun setUp() {
        origin = SampleRepo.create(File(tmp, "origin"), factoryRoot)
        worktrees = File(tmp, "worktrees")
    }

    @AfterEach
    fun tearDown() { if (this::env.isInitialized) env.close() }

    /** Starts builder + verifier workers (separate queues) wired to real activity implementations. */
    private fun start(model: ScriptedModelGateway, sandbox: SandboxRunner = HostSandboxRunner(factoryRoot = factoryRoot)) {
        // Time skipping off: real subprocesses run for seconds and must not race simulated activity timeouts.
        env = TestWorkflowEnvironment.newInstance(
            TestEnvironmentOptions.newBuilder()
                .setWorkflowClientOptions(FactoryDataConverter.clientOptions())
                .setUseTimeskipping(false)
                .build(),
        )
        val builder = env.newWorker(TaskWorkflowImpl.BUILDER_QUEUE)
        builder.registerWorkflowImplementationTypes(TaskWorkflowImpl::class.java)
        builder.registerActivitiesImplementations(
            BuilderActivitiesImpl(
                git = CliGitClient(SystemProcessRunner(), File(tmp, "mirrors")),
                model = model,
                worktreeRoot = worktrees,
            ),
        )
        env.newWorker(TaskWorkflowImpl.VERIFIER_QUEUE)
            .registerActivitiesImplementations(VerifierActivitiesImpl(factoryRoot = factoryRoot, sandboxRunner = sandbox))
        env.start()
    }

    private fun stub(id: String) = env.workflowClient.newWorkflowStub(
        TaskWorkflow::class.java,
        WorkflowOptions.newBuilder().setTaskQueue(TaskWorkflowImpl.BUILDER_QUEUE).setWorkflowId(id).build(),
    )

    private fun spec(id: String, tier: RiskTier = RiskTier.LOW) = SpecRef(id, origin.path, SampleRepo.SPEC_PATH, tier)

    private fun leftoverWorktrees() = worktrees.listFiles { f -> f.isDirectory }?.toList().orEmpty()

    // 1 ------------------------------------------------------------------------------------------
    @Test
    fun `happy path - a correct patch passes check and holdout and yields a pull request`() {
        val model = ScriptedModelGateway(listOf(SampleRepo.goodFromBaseline))
        start(model)

        val result = stub("it-happy").run(spec("it-happy"))

        val pr = assertInstanceOf(WorkResult.PullRequest::class.java, result)
        assertTrue(pr.url.isNotBlank())
        assertEquals(1, model.prompts.size, "one attempt should be enough")
        assertTrue(model.prompts.single().contains("goodbye"), "prompt carries the spec")
        assertTrue(leftoverWorktrees().isEmpty(), "sandbox torn down")
    }

    // 2 ------------------------------------------------------------------------------------------
    @Test
    fun `bad patch then good - failure output is fed back and the second attempt passes`() {
        val model = ScriptedModelGateway(listOf(SampleRepo.badTypo, SampleRepo.fixAfterTypo))
        start(model)

        val result = stub("it-retry").run(spec("it-retry"))

        assertInstanceOf(WorkResult.PullRequest::class.java, result)
        assertEquals(2, model.prompts.size, "the workflow must have cycled, not passed first time")
        assertFalse(model.prompts[0].contains("Previous attempts failed"), "first prompt has no feedback")
        assertTrue(model.prompts[1].contains("Previous attempts failed verification"), "second prompt carries feedback")
        assertTrue(model.prompts[1].contains("expected goodbye but was goodby"), "real gradle failure text reached the model")
        assertTrue(leftoverWorktrees().isEmpty())
    }

    // 3 ------------------------------------------------------------------------------------------
    @Test
    fun `exhaustion - a model that never fixes the bug escalates after three attempts and cleans up`() {
        val model = ScriptedModelGateway((1..3).map { SampleRepo.uselessNewFile(it) })
        start(model)

        val result = stub("it-exhaust").run(spec("it-exhaust"))

        val escalated = assertInstanceOf(WorkResult.Escalated::class.java, result)
        assertTrue(escalated.reason.contains("max attempts"), escalated.reason)
        assertEquals(3, model.prompts.size)
        assertTrue(leftoverWorktrees().isEmpty(), "teardown must run on the escalation path")
    }

    // 4 ------------------------------------------------------------------------------------------
    @Test
    fun `holdout wall - a patch that plants a file under holdout is refused before it touches the sandbox`() {
        val model = ScriptedModelGateway(listOf(SampleRepo.touchesHoldout))
        start(model)

        // PatchGuard throws in implement(); the activity fails, so the workflow fails (and still tears down).
        assertThrows(WorkflowException::class.java) { stub("it-holdout").run(spec("it-holdout")) }

        assertTrue(leftoverWorktrees().isEmpty(), "teardown runs in finally even when the workflow fails")
    }

    // 5 ------------------------------------------------------------------------------------------
    @Test
    fun `defence in depth - the holdout gate rejects a committed patch that slipped past the builder guard`() {
        val model = ScriptedModelGateway(listOf(SampleRepo.goodFromBaseline))
        start(model)

        // Drive the activities directly: provision, then commit a fix PLUS a holdout file as a compromised builder would.
        val builder = BuilderActivitiesImpl(CliGitClient(SystemProcessRunner(), File(tmp, "mirrors")), model, worktrees, heartbeat = {})
        val sandbox = builder.provisionSandbox(spec("it-slip"))
        val wt = File(sandbox.worktreePath)
        File(wt, SampleRepo.GREETER).writeText(File(wt, SampleRepo.GREETER).readText().replace("hello", "goodbye"))
        File(wt, "holdout").mkdirs()
        File(wt, "holdout/Cheat.kt").writeText("// cheat\n")
        val sha = CliGitClient(SystemProcessRunner()).commitAll(wt, "compromised")

        val report = VerifierActivitiesImpl(factoryRoot = factoryRoot).runChecks(sandbox, sha)

        assertFalse(report.passed, "gradle check passes, but the holdout gate must still fail")
        assertTrue(report.failures.any { it.startsWith("FAIL [protected-paths]") && it.contains("holdout/Cheat.kt") }, report.failures.toString())
        builder.teardownSandbox(sandbox)
    }

    // 6 ------------------------------------------------------------------------------------------
    @Test
    fun `high tier - waits for approval then opens a pull request carrying the approver`() {
        val model = ScriptedModelGateway(listOf(SampleRepo.goodFromBaseline))
        start(model)
        val id = "it-high"
        val s = stub(id)

        WorkflowClient.start(s::run, spec(id, RiskTier.HIGH))
        s.approve("test-operator")  // buffered in history; the workflow reads it after checks pass

        val result = env.workflowClient.newUntypedWorkflowStub(id).getResult(WorkResult::class.java)
        val pr = assertInstanceOf(WorkResult.PullRequest::class.java, result)
        assertEquals("test-operator", pr.approvedBy)
        assertTrue(leftoverWorktrees().isEmpty())
    }

    // 7, 8: the same loop with the verifier running both gates in throwaway containers ----------------------------
    private fun dockerSandbox(): SandboxRunner {
        val cfg = DockerSandboxConfig.fromEnv()
        val present = listOf(cfg.checkImage, cfg.holdoutImage).all {
            runCatching { ProcessBuilder("docker", "image", "inspect", it).redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)
        }
        assumeTrue(present, "docker images missing; run ./scripts/factory-compose.sh build")
        return DockerSandboxRunner(cfg)
    }

    @Test
    fun `in containers - happy path yields a pull request`() {
        val model = ScriptedModelGateway(listOf(SampleRepo.goodFromBaseline))
        start(model, dockerSandbox())

        val result = stub("it-docker-happy").run(spec("it-docker-happy"))

        assertInstanceOf(WorkResult.PullRequest::class.java, result)
        assertTrue(leftoverWorktrees().isEmpty())
    }

    @Test
    fun `in containers - a bad patch is caught by the real check, fed back, and fixed on the second attempt`() {
        val model = ScriptedModelGateway(listOf(SampleRepo.badTypo, SampleRepo.fixAfterTypo))
        start(model, dockerSandbox())

        val result = stub("it-docker-retry").run(spec("it-docker-retry"))

        assertInstanceOf(WorkResult.PullRequest::class.java, result)
        assertEquals(2, model.prompts.size)
        assertTrue(model.prompts[1].contains("expected goodbye but was goodby"), "failure text from the container reached the model")
        assertTrue(leftoverWorktrees().isEmpty())
    }
}
