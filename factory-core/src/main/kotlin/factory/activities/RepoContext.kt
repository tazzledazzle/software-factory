package factory.activities

import java.io.File

/** Builds the repo snapshot sent to the model: a file index plus as much source as fits the budget. */
object RepoContext {

    private val SKIP_PREFIXES = listOf("holdout/", ".beads/")
    private val SKIP_SUFFIXES = listOf(".jar", ".png", ".jpg", ".gif", ".ico", ".lock", ".class", ".zip", ".db")

    fun build(worktree: File, trackedFiles: List<String>, budgetChars: Int = 60_000): String {
        val visible = trackedFiles.filter { f ->
            SKIP_PREFIXES.none { f.startsWith(it) } && SKIP_SUFFIXES.none { f.endsWith(it) }
        }
        val sb = StringBuilder("## File index\n")
        visible.take(1_000).forEach { sb.append(it).append('\n') }

        sb.append("\n## File contents\n")
        var remaining = budgetChars
        for (rel in visible) {
            val file = File(worktree, rel)
            if (!file.isFile || file.length() > remaining) continue
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            if ('\u0000' in text) continue
            sb.append("\n### ").append(rel).append("\n```\n").append(text.trimEnd()).append("\n```\n")
            remaining -= text.length
        }
        return sb.toString()
    }
}
