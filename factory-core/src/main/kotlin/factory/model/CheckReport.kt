package factory.model

data class CheckReport(
    val passed: Boolean,
    val failures: List<String> = emptyList(),
)
