package factory.activities

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PatchGuardTest {
    private val diff = "--- a/src/A.kt\n+++ b/src/A.kt\n@@ -1 +1 @@\n-a\n+b\n"

    @Test fun `extracts the fenced diff`() {
        val out = PatchGuard.extractDiff("Here you go\n```diff\n$diff```\nbye")
        assertEquals(diff, out)
    }

    @Test fun `rejects a response with no diff block`() {
        assertThrows(PatchGuard.Rejected::class.java) { PatchGuard.extractDiff("no patch here") }
    }

    @Test fun `allows ordinary paths`() = PatchGuard.check(diff)

    @Test fun `rejects holdout paths`() {
        assertThrows(PatchGuard.Rejected::class.java) {
            PatchGuard.check("--- a/holdout/src/X.kt\n+++ b/holdout/src/X.kt\n@@ -1 +1 @@\n-a\n+b\n")
        }
    }

    @Test fun `rejects new files created under holdout`() {
        assertThrows(PatchGuard.Rejected::class.java) {
            PatchGuard.check("--- /dev/null\n+++ b/holdout/New.kt\n@@ -0,0 +1 @@\n+x\n")
        }
    }

    @Test fun `rejects path traversal`() {
        assertThrows(PatchGuard.Rejected::class.java) {
            PatchGuard.check("--- a/../evil\n+++ b/../evil\n@@ -1 +1 @@\n-a\n+b\n")
        }
    }
}
