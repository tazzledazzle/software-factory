package holdout

sealed class CriterionResult {
    data class Pass(val criterionId: String) : CriterionResult()
    data class Fail(val criterionId: String, val reason: String) : CriterionResult()
}
