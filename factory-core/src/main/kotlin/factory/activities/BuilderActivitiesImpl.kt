package factory.activities

import factory.gateway.AnthropicModelGateway
import factory.gateway.ModelGateway
import factory.git.CliGitClient
import factory.git.GitClient
import factory.model.Sandbox
import factory.model.SpecRef
import factory.model.WorkResult
import factory.support.SystemProcessRunner
import io.temporal.activity.Activity
import org.slf4j.LoggerFactory
import java.io.File
import java.util.UUID

class BuilderActivitiesImpl(
    private val git: GitClient = CliGitClient(SystemProcessRunner()),
    private val model: ModelGateway = AnthropicModelGateway.fromEnv(),
    private val worktreeRoot: File = File("/tmp/factory-worktrees"),
    private val heartbeat: (String) -> Unit = { Activity.getExecutionContext().heartbeat(it) },
) : BuilderActivities {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun provisionSandbox(spec: SpecRef): Sandbox {
        val id = UUID.randomUUID().toString().take(8)
        val path = File(worktreeRoot, "${spec.id}-$id")
        val branch = "factory/${spec.id}-$id"
        log.info("[builder] provisioning sandbox at $path (branch $branch) for spec=${spec.id}")

        val mirror = git.syncMirror(spec.repoUrl) { heartbeat("syncing ${spec.repoUrl}") }
        git.addWorktree(mirror, path, branch)
        heartbeat("sandbox provisioned")
        return Sandbox(id = id, worktreePath = path.path)
    }

    override fun implement(sandbox: Sandbox, spec: SpecRef): String {
        log.info("[builder] implementing spec=${spec.id} in sandbox=${sandbox.id}")
        val worktree = File(sandbox.worktreePath)

        val specFile = File(worktree, spec.specPath)
        require(specFile.isFile) { "spec file ${spec.specPath} not found in sandbox ${sandbox.id}" }

        val prompt = buildPrompt(
            specText = specFile.readText(),
            repoContext = RepoContext.build(worktree, git.listFiles(worktree)),
            priorFailures = feedbackFile(sandbox).takeIf { it.isFile }?.readText(),
        )
        heartbeat("calling model")
        val response = model.complete(SYSTEM_PROMPT, prompt) { heartbeat("waiting for model") }

        val diff = PatchGuard.extractDiff(response)
        PatchGuard.check(diff)
        git.applyPatch(worktree, diff)
        val sha = git.commitAll(worktree, "factory: implement ${spec.id}")
        heartbeat("patch committed $sha")
        return sha
    }

    override fun feedback(sandbox: Sandbox, failures: List<String>) {
        log.info("[builder] recording ${failures.size} failure(s) for sandbox=${sandbox.id}")
        // Kept beside (not inside) the worktree so it is never committed; the next implement() reads it.
        feedbackFile(sandbox).appendText("Attempt failed with:\n" + failures.joinToString("\n") { "- $it" } + "\n\n")
    }

    override fun openPullRequest(sandbox: Sandbox, patch: String, approvedBy: String?): WorkResult {
        val prUrl = "https://github.com/stub/repo/pull/0-${sandbox.id}"
        log.info("[builder] opening PR $prUrl  approvedBy=$approvedBy")
        // TODO: push worktree branch and call GitHub API
        return WorkResult.PullRequest(url = prUrl, approvedBy = approvedBy)
    }

    override fun teardownSandbox(sandbox: Sandbox) {
        log.info("[builder] tearing down sandbox=${sandbox.id} at ${sandbox.worktreePath}")
        feedbackFile(sandbox).delete()
        val path = File(sandbox.worktreePath)
        if (!path.exists()) {
            log.info("[builder] sandbox=${sandbox.id} already gone")
            return
        }
        git.removeWorktree(path)
    }

    private fun feedbackFile(sandbox: Sandbox) = File(sandbox.worktreePath + ".feedback.txt")

    private fun buildPrompt(specText: String, repoContext: String, priorFailures: String?) = buildString {
        append("# Task specification\n\n").append(specText.trim()).append("\n\n")
        append("# Repository\n\n").append(repoContext).append('\n')
        if (!priorFailures.isNullOrBlank()) {
            append("\n# Previous attempts failed verification\n\n").append(priorFailures)
            append("The repository above already includes your earlier changes. Produce a diff that fixes these failures.\n")
        }
    }

    private companion object {
        val SYSTEM_PROMPT = """
            You are the builder in an automated software factory. Implement the task specification by modifying the repository.
            Respond with exactly one unified diff in a fenced ```diff block, applicable with `git apply` from the repository root.
            Use a/ and b/ path prefixes. Do not modify anything under holdout/. Put no prose outside the fence.
        """.trimIndent()
    }
}
