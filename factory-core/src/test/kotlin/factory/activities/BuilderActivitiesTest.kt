package factory.activities

import factory.gateway.ModelGateway
import factory.git.CliGitClient
import factory.model.SpecRef
import factory.support.SystemProcessRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Real git (local repo, no network) with a fake model gateway. */
class BuilderActivitiesTest {

    @TempDir lateinit var tmp: File
    private lateinit var origin: File
    private val prompts = mutableListOf<String>()
    private var reply = ""
    private val beats = mutableListOf<String>()

    private val gateway = ModelGateway { _, user, _ -> prompts += user; reply }
    private lateinit var activities: BuilderActivitiesImpl
    private lateinit var spec: SpecRef

    private fun sh(dir: File, vararg cmd: String) {
        val p = ProcessBuilder(*cmd).directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "${cmd.joinToString(" ")}: $out" }
    }

    @BeforeEach
    fun setUp() {
        origin = File(tmp, "origin").apply { mkdirs() }
        File(origin, "approved").mkdirs()
        File(origin, "approved/SPEC.md").writeText("Make greeting say goodbye.")
        File(origin, "Greeter.kt").writeText("fun greet() = \"hello\"\n")
        sh(origin, "git", "init", "-q", "-b", "main")
        sh(origin, "git", "-c", "user.name=t", "-c", "user.email=t@t", "add", "-A")
        sh(origin, "git", "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "init")

        activities = BuilderActivitiesImpl(
            git = CliGitClient(SystemProcessRunner(), File(tmp, "mirrors")),
            model = gateway,
            worktreeRoot = File(tmp, "worktrees"),
            heartbeat = { beats += it },
        )
        spec = SpecRef("t1", origin.path, "approved/SPEC.md")
    }

    private val goodDiff = "```diff\n--- a/Greeter.kt\n+++ b/Greeter.kt\n@@ -1 +1 @@\n-fun greet() = \"hello\"\n+fun greet() = \"goodbye\"\n```"

    @Test fun `provision creates an isolated worktree and heartbeats`() {
        val sb = activities.provisionSandbox(spec)
        assertTrue(File(sb.worktreePath, "Greeter.kt").isFile)
        assertTrue(File(sb.worktreePath, ".git").exists())
        assertTrue(beats.contains("sandbox provisioned"))
        activities.teardownSandbox(sb)
    }

    @Test fun `implement applies the patch commits it and returns the sha`() {
        val sb = activities.provisionSandbox(spec)
        reply = goodDiff
        val sha = activities.implement(sb, spec)
        assertTrue(sha.matches(Regex("[0-9a-f]{40}")))
        assertEquals("fun greet() = \"goodbye\"\n", File(sb.worktreePath, "Greeter.kt").readText())
        assertTrue(prompts.single().contains("Make greeting say goodbye."))
        activities.teardownSandbox(sb)
    }

    @Test fun `implement refuses a patch that touches holdout`() {
        val sb = activities.provisionSandbox(spec)
        reply = "```diff\n--- /dev/null\n+++ b/holdout/Cheat.kt\n@@ -0,0 +1 @@\n+x\n```"
        assertThrows(PatchGuard.Rejected::class.java) { activities.implement(sb, spec) }
        assertFalse(File(sb.worktreePath, "holdout").exists())
        activities.teardownSandbox(sb)
    }

    @Test fun `a patch that does not apply fails the activity instead of being swallowed`() {
        val sb = activities.provisionSandbox(spec)
        reply = "```diff\n--- a/Greeter.kt\n+++ b/Greeter.kt\n@@ -1 +1 @@\n-nonsense\n+x\n```"
        assertThrows(factory.git.GitFailure::class.java) { activities.implement(sb, spec) }
        activities.teardownSandbox(sb)
    }

    @Test fun `feedback is included in the next implement prompt`() {
        val sb = activities.provisionSandbox(spec)
        reply = goodDiff
        activities.feedback(sb, listOf("GreeterTest expected goodbye"))
        activities.implement(sb, spec)
        assertTrue(prompts.single().contains("GreeterTest expected goodbye"))
        activities.teardownSandbox(sb)
    }

    @Test fun `teardown removes the worktree and is idempotent`() {
        val sb = activities.provisionSandbox(spec)
        activities.teardownSandbox(sb)
        assertFalse(File(sb.worktreePath).exists())
        activities.teardownSandbox(sb)
    }

    @Test fun `repo context never includes holdout files`() {
        File(tmp, "wt/holdout").mkdirs()
        File(tmp, "wt/holdout/Secret.kt").writeText("SECRET")
        File(tmp, "wt/Ok.kt").writeText("ok")
        val ctx = RepoContext.build(File(tmp, "wt"), listOf("holdout/Secret.kt", "Ok.kt"))
        assertFalse(ctx.contains("SECRET") || ctx.contains("holdout/Secret.kt"))
        assertTrue(ctx.contains("Ok.kt"))
    }
}
