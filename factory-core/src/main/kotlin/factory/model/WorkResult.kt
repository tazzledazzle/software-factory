package factory.model

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo

/**
 * Crosses Temporal's JSON boundary as an activity result and as the workflow result, always typed as the
 * base class — so the JSON must carry a `type` discriminator or Jackson cannot pick a subclass.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(WorkResult.PullRequest::class, name = "pull_request"),
    JsonSubTypes.Type(WorkResult.Escalated::class, name = "escalated"),
)
sealed class WorkResult {
    data class PullRequest(val url: String, val approvedBy: String?) : WorkResult()
    data class Escalated(val spec: SpecRef, val reason: String) : WorkResult()
}
