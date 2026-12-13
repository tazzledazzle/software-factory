package holdout

/**
 * One independent judgement about a builder's patch. Implementations must be deterministic and must
 * fail closed: anything that prevents a verdict (bad ref, git error) is a [CriterionResult.Fail].
 * Every implementation in `holdout/criteria` needs a matching `*Test` meta-test (enforced by the
 * `checkCriteriaHaveTests` Gradle gate) proving it rejects a known-bad patch and accepts a known-good one.
 */
interface AcceptanceCriterion {
    val id: String
    fun evaluate(patchRef: String): CriterionResult
}
