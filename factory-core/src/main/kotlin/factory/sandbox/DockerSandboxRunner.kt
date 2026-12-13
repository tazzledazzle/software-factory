package factory.sandbox

import factory.config.nonBlank
import factory.support.ProcessFailure
import factory.support.ProcessResult
import factory.support.ProcessRunner
import factory.support.SystemProcessRunner
import factory.support.run
import java.io.File
import java.time.Duration
import java.util.UUID

data class DockerSandboxConfig(
    val checkImage: String = "factory/sandbox-check:local",
    val holdoutImage: String = "factory/sandbox-holdout:local",
    /** `none` by default. Anything else (a proxy network) is a deliberate, reviewed choice. */
    val network: String = "none",
    val cpus: String = "2",
    val memory: String = "4g",
    val uid: String,
    val gid: String,
    /** Optional pre-warmed Gradle dependency cache (docker volume name or host path), mounted read-only. */
    val gradleRoDepCache: String? = null,
    val dockerBinary: String = "docker",
) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): DockerSandboxConfig {
            val d = DockerSandboxConfig(uid = "0", gid = "0")
            return DockerSandboxConfig(
                checkImage = env.nonBlank("FACTORY_SANDBOX_CHECK_IMAGE") ?: d.checkImage,
                holdoutImage = env.nonBlank("FACTORY_SANDBOX_HOLDOUT_IMAGE") ?: d.holdoutImage,
                network = env.nonBlank("FACTORY_SANDBOX_NETWORK") ?: d.network,
                cpus = env.nonBlank("FACTORY_SANDBOX_CPUS") ?: d.cpus,
                memory = env.nonBlank("FACTORY_SANDBOX_MEMORY") ?: d.memory,
                // Files the sandbox writes into the worktree must belong to the worker's user, not root.
                uid = env.nonBlank("FACTORY_UID") ?: idOf("-u"),
                gid = env.nonBlank("FACTORY_GID") ?: idOf("-g"),
                gradleRoDepCache = env.nonBlank("FACTORY_SANDBOX_GRADLE_RO_CACHE"),
            )
        }

        private fun idOf(flag: String): String =
            runCatching { ProcessBuilder("id", flag).start().inputStream.bufferedReader().readText().trim() }
                .getOrNull()?.takeIf { it.matches(Regex("\\d+")) } ?: "1000"
    }
}

/**
 * Runs the gates in throwaway containers, one per gate, so the two never share a filesystem view:
 *
 *  - **check**: the worktree is the only host path mounted (read-write); no network; read-only root
 *    filesystem; non-root; all capabilities dropped; CPU, memory and pid limits. The holdout suite is not
 *    in this image and not mounted.
 *  - **holdout**: the worktree (and the git object store it points at) mounted *read-only*; no network;
 *    the holdout suite lives only in this image.
 *
 * Host paths are passed straight to `docker run -v`, so the process that calls this must see the worktree at
 * the same absolute path the Docker daemon does (true on the host, and in compose via same-path bind mounts).
 */
class DockerSandboxRunner(
    private val config: DockerSandboxConfig,
    private val runner: ProcessRunner = SystemProcessRunner(),
    private val newId: () -> String = { UUID.randomUUID().toString().take(8) },
) : SandboxRunner {

    override fun runChecks(worktree: File, timeout: Duration, onTick: () -> Unit): ProcessResult {
        val name = "factory-check-${newId()}"
        return runContainer(name, checkCommand(name, worktree), timeout, onTick)
    }

    override fun runHoldout(worktree: File, patchRef: String, timeout: Duration, onTick: () -> Unit): ProcessResult {
        val name = "factory-holdout-${newId()}"
        return runContainer(name, holdoutCommand(name, worktree, patchRef), timeout, onTick)
    }

    internal fun checkCommand(name: String, worktree: File): List<String> = buildList {
        add(config.dockerBinary); add("run"); add("--rm"); add("--name"); add(name)
        addAll(hardening(pids = 512))
        addAll(listOf("--network", config.network, "--cpus", config.cpus, "--memory", config.memory))
        addAll(listOf("--user", "${config.uid}:${config.gid}"))
        // Writable scratch only where the JVM and Gradle need it; the image's root filesystem stays read-only.
        addAll(listOf("--tmpfs", "/tmp:rw,exec,mode=1777,size=1g"))
        addAll(listOf("--tmpfs", "/gradle-home:rw,exec,mode=1777,size=2g"))
        addAll(listOf("-e", "GRADLE_USER_HOME=/gradle-home", "-e", "HOME=/tmp"))
        addAll(listOf("-v", "${worktree.canonicalPath}:/workspace:rw", "-w", "/workspace"))
        config.gradleRoDepCache?.let {
            addAll(listOf("-v", "$it:/ro-dep-cache:ro", "-e", "GRADLE_RO_DEP_CACHE=/ro-dep-cache/caches"))
        }
        add(config.checkImage)
        addAll(listOf("check", "--console=plain", "--offline", "--no-daemon"))
    }

    internal fun holdoutCommand(name: String, worktree: File, patchRef: String): List<String> = buildList {
        add(config.dockerBinary); add("run"); add("--rm"); add("--name"); add(name)
        addAll(hardening(pids = 128))
        addAll(listOf("--network", "none", "--cpus", "1", "--memory", "1g"))
        addAll(listOf("--user", "${config.uid}:${config.gid}"))
        addAll(listOf("--tmpfs", "/tmp:rw,exec,mode=1777,size=256m"))
        addAll(listOf("-e", "HOME=/tmp", "-e", "FACTORY_SANDBOX_PATH=/workspace"))
        // A linked worktree's .git file points at the mirror by absolute path; git needs it, read-only.
        addAll(listOf("-e", "GIT_CONFIG_COUNT=1", "-e", "GIT_CONFIG_KEY_0=safe.directory", "-e", "GIT_CONFIG_VALUE_0=*"))
        addAll(listOf("-v", "${worktree.canonicalPath}:/workspace:ro"))
        gitCommonDir(worktree)?.let { addAll(listOf("-v", "${it.path}:${it.path}:ro")) }
        add(config.holdoutImage)
        add(patchRef)
    }

    private fun hardening(pids: Int) = listOf(
        "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges", "--pids-limit", pids.toString(),
    )

    private fun runContainer(name: String, command: List<String>, timeout: Duration, onTick: () -> Unit): ProcessResult {
        val result = try {
            runner.run(command, null, emptyMap(), timeout, onTick)
        } catch (e: ProcessFailure) {
            // Killing the docker CLI does not stop the container; make sure a timed-out sandbox dies.
            try {
                runner.run(config.dockerBinary, "rm", "-f", name, timeout = Duration.ofSeconds(30))
            } catch (_: Exception) {
                // best effort: the original failure is the one worth reporting
            }
            throw e
        }
        // `docker run` itself failed (daemon unreachable, image missing, bad flags) or the entrypoint could not
        // start. That is an infrastructure fault, not evidence about the patch.
        if (result.exitCode in INFRA_EXIT_CODES) {
            throw ProcessFailure("sandbox container $name could not run (exit ${result.exitCode}): ${result.output.trim().take(500)}")
        }
        return result
    }

    internal companion object {
        /** 125 = docker daemon error, 126 = command not executable, 127 = command not found. */
        val INFRA_EXIT_CODES = setOf(125, 126, 127)

        /** For a linked worktree, the mirror repository its `.git` file points into; null for a normal clone. */
        fun gitCommonDir(worktree: File): File? {
            val dotGit = File(worktree, ".git")
            if (!dotGit.isFile) return null
            val gitdir = dotGit.readText().lineSequence().firstOrNull { it.startsWith("gitdir:") }
                ?.removePrefix("gitdir:")?.trim() ?: return null
            // <mirror>/worktrees/<name>  ->  <mirror>
            return File(gitdir).parentFile?.parentFile?.canonicalFile
        }
    }
}
