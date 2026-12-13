package factory.config

import factory.gateway.AnthropicModelGateway
import factory.gateway.ModelGatewayException
import factory.sandbox.DockerSandboxConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.File

/** Compose passes unset variables as empty strings; every one of these must behave as if it were unset. */
class BlankEnvTest {

    @Test fun `nonBlank treats empty and whitespace as unset`() {
        val env = mapOf("A" to "", "B" to "   ", "C" to " x ")
        assertNull(env.nonBlank("A")); assertNull(env.nonBlank("B")); assertNull(env.nonBlank("MISSING"))
        assertEquals("x", env.nonBlank("C"))
    }

    @Test fun `worker config ignores blank variables`() {
        val c = WorkerConfig.from(mapOf(
            "FACTORY_ROLE" to "", "FACTORY_SANDBOX" to " ", "TEMPORAL_ADDRESS" to "",
            "FACTORY_WORKTREE_ROOT" to "", "FACTORY_MIRROR_ROOT" to "", "FACTORY_ROOT" to "",
        ))
        assertEquals(WorkerConfig(), c.copy(factoryRoot = File(".")))
    }

    @Test fun `sandbox config falls back to defaults for blank variables`() {
        val c = DockerSandboxConfig.fromEnv(mapOf(
            "FACTORY_SANDBOX_NETWORK" to "", "FACTORY_SANDBOX_CPUS" to "", "FACTORY_SANDBOX_MEMORY" to " ",
            "FACTORY_SANDBOX_CHECK_IMAGE" to "", "FACTORY_SANDBOX_GRADLE_RO_CACHE" to "", "FACTORY_UID" to "501", "FACTORY_GID" to "20",
        ))
        assertEquals("none", c.network, "an empty network must never become '' (docker would reject it, or worse, default to bridge)")
        assertEquals("2", c.cpus); assertEquals("4g", c.memory)
        assertEquals("factory/sandbox-check:local", c.checkImage)
        assertNull(c.gradleRoDepCache)
    }

    @Test fun `a blank api key is reported as missing`() {
        val gateway = AnthropicModelGateway.fromEnv(mapOf("ANTHROPIC_API_KEY" to " "))
        assertThrows(ModelGatewayException::class.java) { gateway.complete("s", "u") {} }
    }
}
