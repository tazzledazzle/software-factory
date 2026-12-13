package factory.model

sealed class WorkResult {
    data class PullRequest(val url: String, val approvedBy: String?) : WorkResult()
    data class Escalated(val spec: SpecRef, val reason: String) : WorkResult()
}
