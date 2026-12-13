package factory.activities

import factory.model.Sandbox
import factory.support.ProcessFailure
import factory.support.ProcessResult
import factory.support.ProcessRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class VerifierActivitiesTest {

    @TempDir lateinit var tmp: File

    private data class Call(val cmd: List<String>, val dir: File?, val env: Map<String, String>)
    private val calls = mutableListOf<Call>()

    private fun verifier(vararg results: ProcessResult): VerifierActivitiesImpl {
        val queue = ArrayDeque(results.toList())
        return VerifierActivitiesImpl(
            runner = ProcessRunner { cmd, dir, env, _, _ -> calls += Call(cmd, dir, env); queue.removeFirst() },
            factoryRoot = File(tmp, "factory").apply { mkdirs() },
        )
    }

    private fun sandbox(withGradlew: Boolean = true): Sandbox {
        val wt = File(tmp, "wt").apply { mkdirs() }
        if (withGradlew) File(wt, "gradlew").apply { writeText("#!/bin/sh"); setExecutable(true) }
        return Sandbox("s1", wt.path)
    }

    @Test fun `passes when check and holdout both exit 0`() {
        val report = verifier(ProcessResult(0, "ok"), ProcessResult(0, "")).runChecks(sandbox(), "abc123")
        assertTrue(report.passed)
        assertEquals(2, calls.size)
        assertEquals(File(tmp, "wt").canonicalFile, calls[0].dir)
        assertEquals("--args=abc123", calls[1].cmd.first { it.startsWith("--args") })
        assertEquals(File(tmp, "wt").canonicalPath, calls[1].env["FACTORY_SANDBOX_PATH"])
    }

    @Test fun `gradle check failure is reported and holdout is not run`() {
        val report = verifier(ProcessResult(1, "> Task :test FAILED\nFooTest > bar FAILED\n")).runChecks(sandbox(), "abc")
        assertFalse(report.passed)
        assertEquals(listOf("gradle check: > Task :test FAILED", "gradle check: FooTest > bar FAILED"), report.failures)
        assertEquals(1, calls.size)
    }

    @Test fun `holdout stdout lines become failures verbatim`() {
        val report = verifier(ProcessResult(0, ""), ProcessResult(1, "criterion-a: nope\ncriterion-b: nope\n")).runChecks(sandbox(), "abc")
        assertFalse(report.passed)
        assertEquals(listOf("criterion-a: nope", "criterion-b: nope"), report.failures)
    }

    @Test fun `failure output is capped to the tail`() {
        val big = (1..500).joinToString("\n") { "line $it" }
        val report = verifier(ProcessResult(1, big)).runChecks(sandbox(), "abc")
        assertEquals(40, report.failures.size)
        assertTrue(report.failures.last().endsWith("line 500"))
    }

    @Test fun `a sandbox without gradlew fails verification`() {
        val report = verifier().runChecks(sandbox(withGradlew = false), "abc")
        assertFalse(report.passed)
        assertTrue(calls.isEmpty())
    }

    @Test fun `inability to run a gate is an activity error not a failed patch`() {
        val v = VerifierActivitiesImpl(
            runner = ProcessRunner { _, _, _, _, _ -> throw ProcessFailure("boom") },
            factoryRoot = File(tmp, "factory").apply { mkdirs() },
        )
        assertThrows(IllegalStateException::class.java) { v.runChecks(sandbox(), "abc") }
    }
}
