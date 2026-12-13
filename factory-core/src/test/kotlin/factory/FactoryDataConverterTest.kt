package factory

import factory.model.CheckReport
import factory.model.RiskTier
import factory.model.Sandbox
import factory.model.SpecRef
import factory.model.WorkResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Every type that crosses a Temporal boundary must survive JSON. Failures here otherwise show up as a
 * workflow task that retries forever, so catch them in milliseconds instead.
 */
class FactoryDataConverterTest {

    private inline fun <reified T : Any> roundTrip(value: T): T {
        val payload = FactoryDataConverter.instance.toPayload(value).get()
        return FactoryDataConverter.instance.fromPayload(payload, T::class.java, T::class.java)
    }

    private val spec = SpecRef("s1", "https://github.com/tazzledazzle/stub-repo-example", "approved/SPEC.md", RiskTier.HIGH)

    @Test fun `SpecRef round-trips`() = assertEquals(spec, roundTrip(spec))

    @Test fun `Sandbox round-trips`() = Sandbox("abc", "/tmp/x").let { assertEquals(it, roundTrip(it)) }

    @Test fun `CheckReport round-trips`() = CheckReport(false, listOf("a", "b")).let { assertEquals(it, roundTrip(it)) }

    @Test fun `WorkResult PullRequest round-trips as the base type`() {
        val value: WorkResult = WorkResult.PullRequest("https://example/pr/1", "op")
        assertEquals(value, roundTrip(value))
    }

    @Test fun `WorkResult Escalated round-trips as the base type`() {
        val value: WorkResult = WorkResult.Escalated(spec, "max attempts")
        assertEquals(value, roundTrip(value))
    }
}
