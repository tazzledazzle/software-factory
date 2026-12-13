package factory.activities

/** Extracts and vets the unified diff the model returns, before it touches the worktree. */
object PatchGuard {

    /** Paths the builder must never modify. `holdout/` is the verifier's private acceptance suite. */
    private val FORBIDDEN_PREFIXES = listOf("holdout/", ".git/", ".beads/")

    class Rejected(message: String) : RuntimeException(message)

    /** Pulls the diff out of the model's fenced ```diff block (the last closing fence wins). */
    fun extractDiff(response: String): String {
        val open = Regex("```(?:diff|patch)[ \\t]*\\r?\\n").find(response)
            ?: throw Rejected("model response contained no ```diff block")
        val bodyStart = open.range.last + 1
        val close = response.lastIndexOf("```")
        val body = if (close >= bodyStart) response.substring(bodyStart, close) else response.substring(bodyStart)
        if (body.isBlank()) throw Rejected("model returned an empty diff")
        return body.trimEnd() + "\n"
    }

    /** Throws [Rejected] if the diff touches a forbidden or out-of-tree path. */
    fun check(diff: String) {
        paths(diff).forEach { path ->
            if (path.startsWith("/") || path.split('/').contains("..")) {
                throw Rejected("patch touches out-of-tree path: $path")
            }
            val normalized = path.removePrefix("./")
            if (FORBIDDEN_PREFIXES.any { normalized.startsWith(it) }) {
                throw Rejected("patch touches protected path: $path")
            }
        }
    }

    internal fun paths(diff: String): Set<String> =
        diff.lineSequence()
            .filter { it.startsWith("--- ") || it.startsWith("+++ ") || it.startsWith("rename ") || it.startsWith("copy ") }
            .map { it.substringAfter(' ').let { p -> if (p.startsWith("from ") || p.startsWith("to ")) p.substringAfter(' ') else p } }
            .map { it.substringBefore('\t').trim().removePrefix("a/").removePrefix("b/") }
            .filter { it.isNotEmpty() && it != "/dev/null" }
            .toSet()
}
