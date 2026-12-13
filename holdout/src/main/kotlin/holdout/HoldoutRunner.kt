package holdout

import holdout.criteria.ProtectedPathsCriterion
import java.io.File
import kotlin.system.exitProcess

/**
 * CLI called by the verifier as `./gradlew :holdout:run --args=<patchRef>` with FACTORY_SANDBOX_PATH set.
 *
 * Contract with `VerifierActivitiesImpl` (do not change without updating it):
 *  - exit 0  -> every criterion passed
 *  - exit !0 -> at least one failed; each failure is one stdout line of the form `FAIL [<id>]: <reason>`
 */
const val EXIT_FAILED = 1
const val EXIT_USAGE = 2

/** Registered criteria. Add new ones here; each needs a meta-test under src/test/.../criteria. */
fun defaultCriteria(sandbox: File): List<AcceptanceCriterion> = listOf(
    ProtectedPathsCriterion(sandbox),
)

/** A criterion that throws is a failure, never a pass and never a crash that hides the other results. */
fun runAll(criteria: List<AcceptanceCriterion>, patchRef: String): List<CriterionResult> =
    criteria.map { criterion ->
        try {
            criterion.evaluate(patchRef)
        } catch (e: Exception) {
            CriterionResult.Fail(criterion.id, "criterion threw ${e.javaClass.simpleName}: ${e.message}")
        }
    }

/** One line per failure, single-line reasons so the verifier can map lines 1:1 to failures. */
fun failureLines(results: List<CriterionResult>): List<String> =
    results.filterIsInstance<CriterionResult.Fail>().map {
        "FAIL [${it.criterionId}]: ${it.reason.replace(Regex("\\s*\\R\\s*"), " ").trim()}"
    }

fun main(args: Array<String>) {
    val patchRef = args.firstOrNull()
    val sandbox = System.getenv("FACTORY_SANDBOX_PATH")?.takeIf { it.isNotBlank() }?.let(::File)
    if (patchRef == null || sandbox == null) {
        println("FAIL [runner]: usage: HoldoutRunner <patchRef> with FACTORY_SANDBOX_PATH set")
        exitProcess(EXIT_USAGE)
    }
    val lines = failureLines(runAll(defaultCriteria(sandbox), patchRef))
    lines.forEach(::println)
    if (lines.isNotEmpty()) exitProcess(EXIT_FAILED)
}
