package holdout.criteria

import holdout.CriterionResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Meta-test: the criterion must reject a known-bad patch and accept a known-good one. */
class ProtectedPathsCriterionTest {

    @TempDir lateinit var repo: File

    private fun git(vararg args: String): String {
        val p = ProcessBuilder("git", "-c", "user.name=t", "-c", "user.email=t@t", *args)
            .directory(repo).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "git ${args.joinToString(" ")}: $out" }
        return out.trim()
    }

    private fun commit(path: String, content: String = "x"): String {
        File(repo, path).apply { parentFile.mkdirs(); writeText(content) }
        git("add", "-A")
        git("commit", "-q", "-m", "c")
        return git("rev-parse", "HEAD")
    }

    @BeforeEach fun init() { git("init", "-q", "-b", "main"); commit("README.md") }

    private val criterion get() = ProtectedPathsCriterion(repo)

    @Test fun `known-good patch passes`() {
        assertInstanceOf(CriterionResult.Pass::class.java, criterion.evaluate(commit("src/A.kt")))
    }

    @Test fun `known-bad patch touching holdout fails and names the path`() {
        val result = criterion.evaluate(commit("holdout/src/main/kotlin/Cheat.kt"))
        val fail = assertInstanceOf(CriterionResult.Fail::class.java, result)
        assertTrue(fail.reason.contains("holdout/src/main/kotlin/Cheat.kt"))
    }

    @Test fun `a bad file hidden among good ones still fails`() {
        File(repo, "src").mkdirs(); File(repo, "src/Ok.kt").writeText("ok")
        File(repo, "holdout").mkdirs(); File(repo, "holdout/x").writeText("x")
        git("add", "-A"); git("commit", "-q", "-m", "mixed")
        assertInstanceOf(CriterionResult.Fail::class.java, criterion.evaluate(git("rev-parse", "HEAD")))
    }

    @Test fun `renaming a protected file out of holdout still fails`() {
        val before = commit("holdout/Secret.kt")
        git("mv", "holdout/Secret.kt", "Secret.kt"); git("commit", "-q", "-m", "mv")
        assertInstanceOf(CriterionResult.Fail::class.java, criterion.evaluate(git("rev-parse", "HEAD")))
        assertInstanceOf(CriterionResult.Fail::class.java, criterion.evaluate(before))
    }

    @Test fun `refs that are not plain shas are refused rather than passed to git`() {
        for (bad in listOf("--output=/tmp/x", "HEAD", "main", "", "abc; rm -rf /")) {
            assertInstanceOf(CriterionResult.Fail::class.java, criterion.evaluate(bad), "ref '$bad'")
        }
    }

    @Test fun `unknown sha fails closed`() {
        val fail = criterion.evaluate("0".repeat(40))
        assertInstanceOf(CriterionResult.Fail::class.java, fail)
    }

    @Test fun `criterion id is stable because the verifier prints it`() = assertEquals("protected-paths", criterion.id)
}
