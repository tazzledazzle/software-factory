package factory.config

import io.temporal.serviceclient.WorkflowServiceStubs
import io.temporal.serviceclient.WorkflowServiceStubsOptions
import java.io.File

enum class Role { ALL, BUILDER, VERIFIER }
enum class SandboxMode { HOST, DOCKER }

/**
 * Everything a worker process reads from its environment, in one testable place.
 *
 * The same image/jar runs as the builder or the verifier (`FACTORY_ROLE`); a role only registers its own
 * activities, so the verifier container never holds the model key and the builder container never holds holdout.
 */
data class WorkerConfig(
    val role: Role = Role.ALL,
    val temporalAddress: String? = null,
    val worktreeRoot: File = File("/tmp/factory-worktrees"),
    val mirrorRoot: File = File("/tmp/factory-repos"),
    val factoryRoot: File = File("."),
    val sandbox: SandboxMode = SandboxMode.HOST,
) {
    val runsBuilder get() = role == Role.ALL || role == Role.BUILDER
    val runsVerifier get() = role == Role.ALL || role == Role.VERIFIER

    companion object {
        fun from(env: Map<String, String> = System.getenv()): WorkerConfig {
            val d = WorkerConfig()
            return WorkerConfig(
                role = enumOf(env["FACTORY_ROLE"], Role.ALL, "FACTORY_ROLE"),
                temporalAddress = env.nonBlank("TEMPORAL_ADDRESS"),
                worktreeRoot = env.nonBlank("FACTORY_WORKTREE_ROOT")?.let(::File) ?: d.worktreeRoot,
                mirrorRoot = env.nonBlank("FACTORY_MIRROR_ROOT")?.let(::File) ?: d.mirrorRoot,
                factoryRoot = File(env.nonBlank("FACTORY_ROOT") ?: "."),
                sandbox = enumOf(env["FACTORY_SANDBOX"], SandboxMode.HOST, "FACTORY_SANDBOX"),
            )
        }

        private inline fun <reified E : Enum<E>> enumOf(raw: String?, default: E, name: String): E {
            if (raw.isNullOrBlank()) return default
            return enumValues<E>().firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
                ?: throw IllegalArgumentException("$name must be one of ${enumValues<E>().joinToString { it.name.lowercase() }}, was '$raw'")
        }

        /** `TEMPORAL_ADDRESS=host:port` selects a remote server; unset means a local dev server. */
        fun temporalService(env: Map<String, String> = System.getenv()): WorkflowServiceStubs =
            env.nonBlank("TEMPORAL_ADDRESS")
                ?.let { WorkflowServiceStubs.newServiceStubs(WorkflowServiceStubsOptions.newBuilder().setTarget(it).build()) }
                ?: WorkflowServiceStubs.newLocalServiceStubs()
    }
}
