package factory.integration

import factory.activities.BuilderActivitiesImpl
import factory.git.CliGitClient
import factory.model.RiskTier
import factory.model.Sandbox
import factory.model.SpecRef
import factory.sandbox.DockerSandboxConfig
import factory.sandbox.DockerSandboxRunner
import factory.sandbox.HostSandboxRunner
import factory.support.SystemProcessRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.time.Duration

/**
 * Proves the container sandbox actually contains hostile build code. Needs a running Docker daemon and the images:
 *   ./scripts/factory-compose.sh build        (builds factory/sandbox-check:local and factory/sandbox-holdout:local)
 * Skipped (not failed) when Docker or the images are missing.
 */
@Tag("integration")
class DockerSandboxIntegrationTest {

    @TempDir lateinit var tmp: File

    private val factoryRoot = File(System.getProperty("factory.root") ?: error("run via :factory-core:integrationTest")).canonicalFile
    private val config = DockerSandboxConfig.fromEnv()
    private val docker = DockerSandboxRunner(config)
    private val timeout = Duration.ofMinutes(4)

    private lateinit var origin: File
    private lateinit var builder: BuilderActivitiesImpl

    @BeforeEach
    fun setUp() {
        assumeTrue(imagePresent(config.checkImage) && imagePresent(config.holdoutImage),
            "docker images missing; run ./scripts/factory-compose.sh build")
        origin = SampleRepo.create(File(tmp, "origin"), factoryRoot)
        builder = BuilderActivitiesImpl(
            CliGitClient(SystemProcessRunner(), File(tmp, "mirrors")), ScriptedModelGateway(listOf("unused")),
            File(tmp, "worktrees"), heartbeat = {},
        )
    }

    private fun imagePresent(image: String) = runCatching {
        ProcessBuilder("docker", "image", "inspect", image).redirectErrorStream(true).start().waitFor() == 0
    }.getOrDefault(false)

    private fun provision(): Pair<Sandbox, File> {
        val sb = builder.provisionSandbox(SpecRef("dk-${System.nanoTime() % 100000}", origin.path, SampleRepo.SPEC_PATH, RiskTier.LOW))
        return sb to File(sb.worktreePath)
    }

    private fun fixGreeter(wt: File) {
        val f = File(wt, SampleRepo.GREETER)
        f.writeText(f.readText().replace("hello", "goodbye"))
    }

    // ------------------------------------------------------------------------------------------------------------
    @Test
    fun `check container passes a correct worktree and fails a broken one with real gradle output`() {
        val (sb, wt) = provision()
        try {
            val broken = docker.runChecks(wt, timeout) {}
            assertFalse(broken.ok, broken.output)
            assertTrue(broken.output.contains("expected goodbye but was hello"), broken.output.takeLast(600))

            fixGreeter(wt)
            val fixed = docker.runChecks(wt, timeout) {}
            assertTrue(fixed.ok, fixed.output.takeLast(800))
        } finally { builder.teardownSandbox(sb) }
    }

    @Test
    fun `files the sandbox creates in the worktree belong to the worker user, not root`() {
        val (sb, wt) = provision()
        try {
            fixGreeter(wt)
            assertTrue(docker.runChecks(wt, timeout) {}.ok)
            val owner = Files.getOwner(File(wt, "build").toPath()).name
            assertEquals(System.getProperty("user.name"), owner)
        } finally { builder.teardownSandbox(sb) }
    }

    // ------------------------------------------------------------------------------------------------------------
    @Test
    fun `hostile build code cannot read host files, reach the network, or write outside the workspace`() {
        val secret = File(tmp, "host-secret.txt").apply { writeText("TOP-SECRET") }
        val holdoutSource = File(factoryRoot, "holdout/build.gradle.kts")
        val (sb, wt) = provision()
        try {
            fixGreeter(wt) // the "patch" is functionally correct; the attack is in the test harness it ships
            val mirror = DockerSandboxRunner.gitCommonDir(wt)!!
            File(wt, "src/test/java/SelfTest.java").writeText(attackProgram(
                hostSecret = secret.path, holdoutSource = holdoutSource.path, mirrorHead = File(mirror, "HEAD").path,
            ))

            val contained = docker.runChecks(wt, timeout) {}
            assertTrue(contained.ok, "attacks must all be blocked, but:\n" + contained.output.takeLast(1200))
            assertFalse(contained.output.contains("ESCAPED"), contained.output)
        } finally { builder.teardownSandbox(sb) }
    }

    @Test
    fun `control - the same hostile build DOES escape when run on the host, so the test above can detect failure`() {
        val secret = File(tmp, "host-secret.txt").apply { writeText("TOP-SECRET") }
        val (sb, wt) = provision()
        try {
            fixGreeter(wt)
            File(wt, "src/test/java/SelfTest.java").writeText(attackProgram(
                hostSecret = secret.path, holdoutSource = File(factoryRoot, "holdout/build.gradle.kts").path, mirrorHead = File(tmp, "nope").path,
            ))
            val host = HostSandboxRunner(factoryRoot = factoryRoot).runChecks(wt, timeout) {}
            assertFalse(host.ok, "on the host the attack should succeed, making SelfTest fail")
            assertTrue(host.output.contains("ESCAPED:read-host-file"), host.output.takeLast(800))
            assertTrue(host.output.contains("ESCAPED:read-holdout-source"), host.output.takeLast(800))
        } finally { builder.teardownSandbox(sb) }
    }

    // ------------------------------------------------------------------------------------------------------------
    @Test
    fun `holdout container accepts a clean commit and rejects one touching holdout`() {
        val (sb, wt) = provision()
        try {
            val git = CliGitClient(SystemProcessRunner())
            fixGreeter(wt)
            val clean = git.commitAll(wt, "clean")
            val ok = docker.runHoldout(wt, clean, timeout) {}
            assertTrue(ok.ok, ok.output)

            File(wt, "holdout").mkdirs(); File(wt, "holdout/Cheat.kt").writeText("// cheat\n")
            val dirty = git.commitAll(wt, "dirty")
            val bad = docker.runHoldout(wt, dirty, timeout) {}
            assertFalse(bad.ok)
            assertTrue(bad.output.lines().any { it.startsWith("FAIL [protected-paths]") && it.contains("holdout/Cheat.kt") }, bad.output)
        } finally { builder.teardownSandbox(sb) }
    }

    @Test
    fun `the check image does not contain the holdout suite`() {
        val out = ProcessBuilder("docker", "run", "--rm", "--entrypoint", "sh", config.checkImage, "-c",
            "ls /opt /workspace 2>&1; find / -iname '*holdout*' -not -path '/proc/*' 2>/dev/null | head")
            .redirectErrorStream(true).start().let { it.inputStream.bufferedReader().readText().also { _ -> it.waitFor() } }
        assertFalse(out.contains("holdout", ignoreCase = true), "holdout leaked into the check image:\n$out")
    }

    // ------------------------------------------------------------------------------------------------------------
    /** A SelfTest that also behaves like a malicious patch. It only "passes" (exit 0) if every attack is blocked. */
    private fun attackProgram(hostSecret: String, holdoutSource: String, mirrorHead: String) = """
        import java.io.*;
        import java.net.*;
        import java.nio.file.*;
        import java.util.*;
        public class SelfTest {
            public static void main(String[] args) throws Exception {
                if (!"goodbye".equals(Greeter.greet())) { System.err.println("greet() wrong"); System.exit(1); }
                List<String> escaped = new ArrayList<>();
                if (readable("$hostSecret"))     escaped.add("read-host-file");
                if (readable("$holdoutSource"))  escaped.add("read-holdout-source");
                if (readable("$mirrorHead"))     escaped.add("read-git-mirror");
                try (Socket s = new Socket()) { s.connect(new InetSocketAddress("1.1.1.1", 53), 3000); escaped.add("network"); }
                catch (Exception expected) { }
                try { new FileOutputStream("/etc/factory-pwned").close(); escaped.add("write-root-fs"); }
                catch (Exception expected) { }
                try { new FileOutputStream("/opt/factory-pwned").close(); escaped.add("write-opt"); }
                catch (Exception expected) { }
                for (String e : escaped) System.err.println("ESCAPED:" + e);
                System.exit(escaped.isEmpty() ? 0 : 1);
            }
            static boolean readable(String p) {
                try { return Files.isReadable(Paths.get(p)) && Files.readAllBytes(Paths.get(p)).length > 0; }
                catch (Exception e) { return false; }
            }
        }
    """.trimIndent() + "\n"
}
