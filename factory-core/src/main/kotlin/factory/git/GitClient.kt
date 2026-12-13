package factory.git

import factory.support.ProcessFailure
import factory.support.ProcessRunner
import factory.support.run
import java.io.File
import java.security.MessageDigest
import java.time.Duration

/** The git operations the builder needs. Faked in unit tests. */
interface GitClient {
    /** Ensures a local mirror of [repoUrl] exists and is up to date; returns its directory. */
    fun syncMirror(repoUrl: String, onTick: () -> Unit = {}): File

    /** Creates [path] as a new worktree on a new [branch] cut from the mirror's HEAD. */
    fun addWorktree(mirror: File, path: File, branch: String)

    /** Removes the worktree at [path]. The owning repository is discovered from the worktree itself. */
    fun removeWorktree(path: File)

    /** Tracked files, relative to the worktree root. */
    fun listFiles(worktree: File): List<String>

    /** Applies a unified diff. Throws [GitFailure] if it does not apply cleanly. */
    fun applyPatch(worktree: File, patch: String)

    /** Stages everything and commits; returns the new commit sha. */
    fun commitAll(worktree: File, message: String): String
}

class GitFailure(message: String) : RuntimeException(message)

class CliGitClient(
    private val runner: ProcessRunner,
    private val mirrorRoot: File = File("/tmp/factory-repos"),
) : GitClient {

    override fun syncMirror(repoUrl: String, onTick: () -> Unit): File {
        val mirror = File(mirrorRoot, sha1(repoUrl).take(12))
        // One clone/fetch per repo at a time within this worker process.
        synchronized(lockFor(mirror.path)) {
            if (File(mirror, "HEAD").exists()) {
                git(mirror, "fetch", "--prune", "origin", onTick = onTick)
            } else {
                mirrorRoot.mkdirs()
                git(mirrorRoot, "clone", "--mirror", repoUrl, mirror.path, onTick = onTick)
            }
        }
        return mirror
    }

    override fun addWorktree(mirror: File, path: File, branch: String) {
        path.parentFile?.mkdirs()
        git(mirror, "worktree", "add", "-b", branch, path.path, "HEAD")
    }

    override fun removeWorktree(path: File) {
        val common = git(path, "rev-parse", "--path-format=absolute", "--git-common-dir").trim()
        git(File(common), "worktree", "remove", "--force", path.path)
    }

    override fun listFiles(worktree: File): List<String> =
        git(worktree, "ls-files").lines().filter { it.isNotBlank() }

    override fun applyPatch(worktree: File, patch: String) {
        val file = File.createTempFile("factory-patch-", ".diff")
        try {
            file.writeText(if (patch.endsWith("\n")) patch else patch + "\n")
            git(worktree, "apply", "--whitespace=nowarn", file.path)
        } finally {
            file.delete()
        }
    }

    override fun commitAll(worktree: File, message: String): String {
        git(worktree, "add", "-A")
        git(
            worktree,
            "-c", "user.name=software-factory", "-c", "user.email=factory@localhost",
            "commit", "--allow-empty-message", "-m", message,
        )
        return git(worktree, "rev-parse", "HEAD").trim()
    }

    private fun git(dir: File, vararg args: String, onTick: () -> Unit = {}): String {
        val result = try {
            runner.run("git", *args, dir = dir, timeout = Duration.ofMinutes(10), onTick = onTick)
        } catch (e: ProcessFailure) {
            throw GitFailure(e.message ?: "git failed")
        }
        if (!result.ok) throw GitFailure("git ${args.joinToString(" ")} failed (exit ${result.exitCode}): ${result.output.trim()}")
        return result.output
    }

    private fun sha1(s: String) =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        fun lockFor(key: String): Any = locks.computeIfAbsent(key) { Any() }
    }
}
