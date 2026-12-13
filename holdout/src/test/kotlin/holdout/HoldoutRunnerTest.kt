package holdout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HoldoutRunnerTest {

    private fun criterion(name: String, block: (String) -> CriterionResult) = object : AcceptanceCriterion {
        override val id = name
        override fun evaluate(patchRef: String) = block(patchRef)
    }

    @Test fun `no criteria means no results and no failure lines`() {
        val results = runAll(emptyList(), "abc")
        assertTrue(results.isEmpty())
        assertTrue(failureLines(results).isEmpty())
    }

    @Test fun `runAll returns Pass for a criterion that passes`() {
        val results = runAll(listOf(criterion("p") { CriterionResult.Pass("p") }), "abc")
        assertInstanceOf(CriterionResult.Pass::class.java, results.single())
    }

    @Test fun `runAll returns Fail for a criterion that fails`() {
        val results = runAll(listOf(criterion("f") { CriterionResult.Fail("f", "deliberate") }), "abc")
        assertEquals("deliberate", (results.single() as CriterionResult.Fail).reason)
    }

    @Test fun `a criterion that throws fails closed and does not hide the others`() {
        val results = runAll(
            listOf(criterion("boom") { error("kaput") }, criterion("ok") { CriterionResult.Pass("ok") }),
            "abc",
        )
        assertEquals(2, results.size)
        assertTrue((results[0] as CriterionResult.Fail).reason.contains("kaput"))
        assertInstanceOf(CriterionResult.Pass::class.java, results[1])
    }

    @Test fun `failure lines follow the verifier contract and stay on one line`() {
        val lines = failureLines(listOf(CriterionResult.Pass("a"), CriterionResult.Fail("b", "line one\nline two")))
        assertEquals(listOf("FAIL [b]: line one line two"), lines)
    }

    @Test fun `passing criteria with a patch ref are the only thing evaluated`() {
        var seen: String? = null
        runAll(listOf(criterion("c") { seen = it; CriterionResult.Pass("c") }), "deadbeef")
        assertEquals("deadbeef", seen)
    }
}
