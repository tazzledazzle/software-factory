package factory.support

import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

data class ProcessResult(val exitCode: Int, val output: String) {
    val ok: Boolean get() = exitCode == 0
}

/** Thrown when a subprocess cannot be started or exceeds its timeout (as opposed to exiting non-zero). */
class ProcessFailure(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Seam over [ProcessBuilder] so activities can be unit-tested with a fake runner.
 * [onTick] is invoked roughly every [TICK_SECONDS] while the process runs, so callers can heartbeat.
 */
fun interface ProcessRunner {
    fun run(
        command: List<String>,
        dir: File?,
        env: Map<String, String>,
        timeout: Duration,
        onTick: () -> Unit,
    ): ProcessResult

    companion object {
        const val TICK_SECONDS = 5L
    }
}

fun ProcessRunner.run(
    vararg command: String,
    dir: File? = null,
    env: Map<String, String> = emptyMap(),
    timeout: Duration = Duration.ofMinutes(5),
    onTick: () -> Unit = {},
): ProcessResult = run(command.toList(), dir, env, timeout, onTick)

class SystemProcessRunner : ProcessRunner {
    override fun run(
        command: List<String>,
        dir: File?,
        env: Map<String, String>,
        timeout: Duration,
        onTick: () -> Unit,
    ): ProcessResult {
        // Merge stderr into stdout and spool to a file so a chatty process can never block on a full pipe.
        val log = File.createTempFile("factory-proc-", ".log")
        try {
            val pb = ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(log)
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            dir?.let { pb.directory(it) }
            pb.environment().putAll(env)

            val process = try {
                pb.start()
            } catch (e: Exception) {
                throw ProcessFailure("cannot start `${command.joinToString(" ")}`: ${e.message}", e)
            }

            val deadline = System.nanoTime() + timeout.toNanos()
            while (!process.waitFor(ProcessRunner.TICK_SECONDS, TimeUnit.SECONDS)) {
                if (System.nanoTime() > deadline) {
                    process.destroyForcibly()
                    throw ProcessFailure("`${command.joinToString(" ")}` timed out after $timeout")
                }
                onTick()
            }
            return ProcessResult(process.exitValue(), log.readText())
        } finally {
            log.delete()
        }
    }
}
