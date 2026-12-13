package factory

import factory.activities.BuilderActivities
import factory.activities.VerifierActivities
import factory.model.RiskTier
import factory.model.SpecRef
import factory.model.WorkResult
import factory.workflow.TaskWorkflow
import factory.workflow.TaskWorkflowImpl
import io.temporal.client.WorkflowOptions
import io.temporal.testing.TestEnvironmentOptions
import io.temporal.testing.TestWorkflowEnvironment
import io.temporal.worker.Worker
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration

class TaskWorkflowTest {

    private lateinit var testEnv: TestWorkflowEnvironment
    private lateinit var builderWorker: Worker
    private lateinit var verifierWorker: Worker

    @BeforeEach
    fun setUp() {
        testEnv = TestWorkflowEnvironment.newInstance(
            TestEnvironmentOptions.newBuilder().setWorkflowClientOptions(FactoryDataConverter.clientOptions()).build(),
        )

        builderWorker = testEnv.newWorker(TaskWorkflowImpl.BUILDER_QUEUE)
        builderWorker.registerWorkflowImplementationTypes(TaskWorkflowImpl::class.java)
        builderWorker.registerActivitiesImplementations(StubBuilderActivities())

        verifierWorker = testEnv.newWorker(TaskWorkflowImpl.VERIFIER_QUEUE)
        verifierWorker.registerActivitiesImplementations(StubVerifierActivities())

        testEnv.start()
    }

    @AfterEach
    fun tearDown() {
        testEnv.close()
    }

    @Test
    fun `low-tier spec completes without approval gate`() {
        val client = testEnv.workflowClient
        val stub = client.newWorkflowStub(
            TaskWorkflow::class.java,
            WorkflowOptions.newBuilder()
                .setTaskQueue(TaskWorkflowImpl.BUILDER_QUEUE)
                .setWorkflowId("test-low-001")
                .build(),
        )

        val result = stub.run(SpecRef("test-low-001", "https://github.com/tazzledazzle/stub-repo-example", "approved/SPEC.md", RiskTier.LOW))

        assertInstanceOf(WorkResult.PullRequest::class.java, result)
        val pr = result as WorkResult.PullRequest
        assertTrue(pr.url.isNotBlank(), "PR URL should be populated")
    }

    @Test
    fun `high-tier spec unblocks after approve signal`() {
        val client = testEnv.workflowClient
        val workflowId = "test-high-001"
        val stub = client.newWorkflowStub(
            TaskWorkflow::class.java,
            WorkflowOptions.newBuilder()
                .setTaskQueue(TaskWorkflowImpl.BUILDER_QUEUE)
                .setWorkflowId(workflowId)
                .build(),
        )

        // Start async so we can send the signal before it completes.
        val execution = io.temporal.client.WorkflowClient.start(
            stub::run,
            SpecRef(workflowId, "https://github.com/tazzledazzle/stub-repo-example", "approved/SPEC.md", RiskTier.HIGH),
        )

        // Advance simulated time past the approval window to confirm timeout path exists,
        // then send the signal to unblock the happy path.
        testEnv.sleep(Duration.ofSeconds(5))
        stub.approve("test-operator")

        val result = client.newUntypedWorkflowStub(workflowId).getResult(WorkResult::class.java)
        assertInstanceOf(WorkResult.PullRequest::class.java, result)
        val pr = result as WorkResult.PullRequest
        assertTrue(pr.approvedBy == "test-operator", "approvedBy should be carried through to the PR")
    }
}
