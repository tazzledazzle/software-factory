package factory.model

enum class RiskTier { LOW, MEDIUM, HIGH }

data class SpecRef(
    val id: String,
    val repoUrl: String,
    val specPath: String,
    val riskTier: RiskTier = RiskTier.LOW,
)
