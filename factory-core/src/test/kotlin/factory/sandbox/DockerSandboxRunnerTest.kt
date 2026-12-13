package factory.sandbox

import factory.support.ProcessFailure
import factory.support.ProcessResult
import factory.support.ProcessRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration

/** The container flags ARE the security boundary, so each one is pinned here. */
class DockerSandboxRunnerTest {

    @TempDir lateinit var tmp: File

    private val config = DockerSandboxConfig(uid = "501", gid = "20")
    private fun runner(proc: ProcessRunner = ProcessRunner { _, _, _, _, _ -> ProcessResult(0, "") }) =
        DockerSandboxRunner(config, proc) { "abcd1234" }

    private fun worktree(withMirror: Boolean = true): File {
        val wt = File(tmp, "wt").apply { mkdirs() }
        if (withMirror) {
            val mirror = File(tmp, "mirror/worktrees/wt").apply { mkdirs() }
            File(wt, ".git").writeText("gitdir: ${mirror.path}\n")
        }
        return wt
    }

    private fun List<String>.valueAfter(flag: String) = this[indexOf(flag) + 1]
    private fun List<String>.values(flag: String) = indices.filter { this[it] == flag }.map { this[it + 1] }

    @Test fun `check container has no network, read-only root, no capabilities and no new privileges`() {
        val cmd = runner().checkCommand("n", worktree())
        assertEquals("none", cmd.valueAfter("--network"))
        assertTrue("--read-only" in cmd)
        assertEquals("ALL", cmd.valueAfter("--cap-drop"))
        assertEquals("no-new-privileges", cmd.valueAfter("--security-opt"))
        assertEquals("501:20", cmd.valueAfter("--user"))
        assertTrue("--rm" in cmd)
        assertFalse("--privileged" in cmd)
        assertEquals("512", cmd.valueAfter("--pids-limit"))
    }

    @Test fun `check container mounts only the worktree from the host`() {
        val wt = worktree()
        val cmd = runner().checkCommand("n", wt)
        assertEquals(listOf("${wt.canonicalPath}:/workspace:rw"), cmd.values("-v"))
    }

    @Test fun `check container runs the baked-in gradle offline and never mounts the holdout image or mirror`() {
        val cmd = runner().checkCommand("n", worktree())
        assertEquals("factory/sandbox-check:local", cmd[cmd.indexOf("factory/sandbox-check:local")])
        assertTrue(cmd.takeLast(4).containsAll(listOf("check", "--offline")), cmd.toString())
        assertFalse(cmd.any { it.contains("holdout") && it != "factory/sandbox-check:local" }, cmd.toString())
    }

    @Test fun `a pre-warmed dependency cache is mounted read-only`() {
        val cmd = DockerSandboxRunner(config.copy(gradleRoDepCache = "factory-gradle-ro"), ProcessRunner { _, _, _, _, _ -> ProcessResult(0, "") })
            .checkCommand("n", worktree())
        assertTrue("factory-gradle-ro:/ro-dep-cache:ro" in cmd.values("-v"))
    }

    @Test fun `holdout container mounts the worktree and git store read-only and has no network`() {
        val wt = worktree()
        val mirror = File(tmp, "mirror").canonicalFile
        val cmd = runner().holdoutCommand("n", wt, "deadbeef")
        assertEquals("none", cmd.valueAfter("--network"))
        assertEquals(listOf("${wt.canonicalPath}:/workspace:ro", "${mirror.path}:${mirror.path}:ro"), cmd.values("-v"))
        assertEquals("factory/sandbox-holdout:local", cmd[cmd.size - 2])
        assertEquals("deadbeef", cmd.last())
    }

    @Test fun `holdout container ignores a config that opens the check network`() {
        val cmd = DockerSandboxRunner(config.copy(network = "bridge"), ProcessRunner { _, _, _, _, _ -> ProcessResult(0, "") })
            .holdoutCommand("n", worktree(), "abc")
        assertEquals("none", cmd.valueAfter("--network"))
    }

    @Test fun `a normal clone needs no extra git mount`() {
        File(tmp, "wt").mkdirs().also { File(tmp, "wt/.git").mkdirs() }
        assertNull(DockerSandboxRunner.gitCommonDir(File(tmp, "wt")))
    }

    @Test fun `gradle failure is a verdict, not an infrastructure error`() {
        val result = runner(ProcessRunner { _, _, _, _, _ -> ProcessResult(1, "FAILED") }).runChecks(worktree(), Duration.ofSeconds(1)) {}
        assertEquals(1, result.exitCode)
    }

    @Test fun `docker daemon errors are infrastructure faults that must not blame the patch`() {
        for (code in listOf(125, 126, 127)) {
            val r = runner(ProcessRunner { _, _, _, _, _ -> ProcessResult(code, "docker: Unable to find image") })
            assertThrows(ProcessFailure::class.java) { r.runChecks(worktree(), Duration.ofSeconds(1)) {} }
        }
    }

    @Test fun `a timed-out container is force-removed`() {
        val calls = mutableListOf<List<String>>()
        val r = runner(ProcessRunner { cmd, _, _, _, _ ->
            calls += cmd
            if (cmd[1] == "run") throw ProcessFailure("timed out") else ProcessResult(0, "")
        })
        assertThrows(ProcessFailure::class.java) { r.runChecks(worktree(), Duration.ofSeconds(1)) {} }
        assertEquals(listOf("docker", "rm", "-f", "factory-check-abcd1234"), calls.last())
    }
}
