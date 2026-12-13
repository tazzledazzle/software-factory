package factory.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class WorkerConfigTest {

    @Test fun `defaults run both roles on the host for local dev`() {
        val c = WorkerConfig.from(emptyMap())
        assertTrue(c.runsBuilder && c.runsVerifier)
        assertEquals(SandboxMode.HOST, c.sandbox)
        assertNull(c.temporalAddress)
    }

    @Test fun `builder role does not run verifier activities and vice versa`() {
        val b = WorkerConfig.from(mapOf("FACTORY_ROLE" to "builder"))
        assertTrue(b.runsBuilder); assertFalse(b.runsVerifier)
        val v = WorkerConfig.from(mapOf("FACTORY_ROLE" to "VERIFIER"))
        assertTrue(v.runsVerifier); assertFalse(v.runsBuilder)
    }

    @Test fun `container settings are read from the environment`() {
        val c = WorkerConfig.from(mapOf(
            "FACTORY_ROLE" to "verifier", "FACTORY_SANDBOX" to "docker", "TEMPORAL_ADDRESS" to "temporal:7233",
            "FACTORY_WORKTREE_ROOT" to "/data/worktrees", "FACTORY_MIRROR_ROOT" to "/data/mirrors",
        ))
        assertEquals(SandboxMode.DOCKER, c.sandbox)
        assertEquals("temporal:7233", c.temporalAddress)
        assertEquals(File("/data/worktrees"), c.worktreeRoot)
        assertEquals(File("/data/mirrors"), c.mirrorRoot)
    }

    @Test fun `a typo in the role fails at startup instead of silently running everything`() {
        val e = assertThrows(IllegalArgumentException::class.java) { WorkerConfig.from(mapOf("FACTORY_ROLE" to "verifer")) }
        assertTrue(e.message!!.contains("FACTORY_ROLE"))
        assertThrows(IllegalArgumentException::class.java) { WorkerConfig.from(mapOf("FACTORY_SANDBOX" to "dokcer")) }
    }
}
