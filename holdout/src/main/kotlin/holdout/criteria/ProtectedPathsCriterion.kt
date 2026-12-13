package holdout.criteria

import holdout.AcceptanceCriterion
import holdout.CriterionResult
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Defence in depth behind the builder's own PatchGuard: the committed patch must not touch the
 * holdout suite or repository metadata. Reads the commit itself, so it still holds if the builder's
 * guard is bypassed or buggy.
 */
class ProtectedPathsCriterion(
    private val sandbox: File,
    private val protectedPrefixes: List<String> = listOf("holdout/", ".git/", ".beads/"),
) : AcceptanceCriterion {

    override val id = "protected-paths"

    override fun evaluate(patchRef: String): CriterionResult {
        // The ref is passed to git; refuse anything that is not a plain commit hash (no option injection).
        if (!SHA.matches(patchRef)) return CriterionResult.Fail(id, "patch ref is not a commit sha: '$patchRef'")

        val out = File.createTempFile("holdout-git-", ".out")
        try {
            val p = ProcessBuilder("git", "-C", sandbox.path, "show", "--name-only", "--no-renames", "--format=", patchRef)
                .redirectErrorStream(true).redirectOutput(out).start()
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return CriterionResult.Fail(id, "git timed out reading $patchRef")
            }
            val text = out.readText()
            if (p.exitValue() != 0) return CriterionResult.Fail(id, "cannot read $patchRef: ${text.trim()}")

            val touched = text.lines().filter { it.isNotBlank() }
                .filter { path -> protectedPrefixes.any { path.removePrefix("./").startsWith(it) } }
            return if (touched.isEmpty()) CriterionResult.Pass(id)
            else CriterionResult.Fail(id, "patch modifies protected paths: ${touched.joinToString(", ")}")
        } finally {
            out.delete()
        }
    }

    private companion object {
        val SHA = Regex("^[0-9a-f]{7,64}$")
    }
}
