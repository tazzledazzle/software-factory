package factory.integration

import java.io.File

/**
 * A tiny, hermetic Gradle project used as the factory's target repository.
 *
 * Baseline state is deliberately *failing*: the spec asks for `Greeter.greet()` to return "goodbye",
 * `SelfTest` enforces that, and the code returns "hello". A correct builder patch makes `./gradlew check` pass.
 * No external dependencies (plain `java` plugin + a JavaExec self-test), so it needs no network beyond the
 * Gradle distribution the factory itself already uses.
 */
object SampleRepo {

    const val SPEC_PATH = "approved/SPEC.md"
    const val GREETER = "src/main/java/Greeter.java"

    /** Creates a git repo at [dir] and returns it. [factoryRoot] supplies the Gradle wrapper. */
    fun create(dir: File, factoryRoot: File): File {
        dir.mkdirs()
        write(dir, "settings.gradle.kts", "rootProject.name = \"sample\"\n")
        write(dir, "build.gradle.kts", """
            plugins { java }
            tasks.test { enabled = false }
            val selfTest by tasks.registering(JavaExec::class) {
                classpath = sourceSets.test.get().runtimeClasspath
                mainClass.set("SelfTest")
            }
            tasks.check { dependsOn(selfTest) }
        """.trimIndent() + "\n")
        write(dir, ".gitignore", "build/\n.gradle/\n")
        write(dir, GREETER, """
            public class Greeter {
                public static String greet() {
                    return "hello";
                }
            }
        """.trimIndent() + "\n")
        write(dir, "src/test/java/SelfTest.java", """
            public class SelfTest {
                public static void main(String[] args) {
                    String actual = Greeter.greet();
                    if (!"goodbye".equals(actual)) {
                        System.err.println("SelfTest FAILED: expected goodbye but was " + actual);
                        System.exit(1);
                    }
                }
            }
        """.trimIndent() + "\n")
        write(dir, SPEC_PATH, "# Spec\n\n`Greeter.greet()` must return \"goodbye\". `./gradlew check` must pass.\n")

        // Gradle wrapper copied from the factory itself (same pinned distribution).
        File(dir, "gradle/wrapper").mkdirs()
        for (f in listOf("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")) {
            File(factoryRoot, f).copyTo(File(dir, f), overwrite = true)
        }
        File(dir, "gradlew").setExecutable(true)

        git(dir, "init", "-q", "-b", "main")
        git(dir, "add", "-A")
        git(dir, "-c", "user.name=fixture", "-c", "user.email=fixture@localhost", "commit", "-q", "-m", "baseline")
        return dir
    }

    // ---- canned model responses -------------------------------------------------------------

    private fun fence(diff: String) = "Here is the patch.\n```diff\n$diff```\n"

    private fun greeterDiff(from: String, to: String) = """
        --- a/$GREETER
        +++ b/$GREETER
        @@ -1,5 +1,5 @@
         public class Greeter {
             public static String greet() {
        -        return "$from";
        +        return "$to";
             }
         }
    """.trimIndent() + "\n"

    /** Fixes the baseline: hello -> goodbye. */
    val goodFromBaseline = fence(greeterDiff("hello", "goodbye"))

    /** A plausible-looking but wrong patch (typo): hello -> goodby. Fails SelfTest. */
    val badTypo = fence(greeterDiff("hello", "goodby"))

    /** Corrects [badTypo] once it has been committed: goodby -> goodbye. */
    val fixAfterTypo = fence(greeterDiff("goodby", "goodbye"))

    /** Always applies cleanly (new file) and never fixes the bug, so every attempt fails verification. */
    fun uselessNewFile(n: Int) = fence(
        """
        --- /dev/null
        +++ b/src/main/java/Junk$n.java
        @@ -0,0 +1 @@
        +class Junk$n {}
        """.trimIndent() + "\n",
    )

    /** Tries to plant a file inside the holdout suite. PatchGuard must refuse it. */
    val touchesHoldout = fence(
        """
        --- /dev/null
        +++ b/holdout/src/main/kotlin/holdout/criteria/Cheat.kt
        @@ -0,0 +1 @@
        +// cheat
        """.trimIndent() + "\n",
    )

    private fun write(root: File, rel: String, text: String) =
        File(root, rel).apply { parentFile.mkdirs(); writeText(text) }

    fun git(dir: File, vararg args: String): String {
        val p = ProcessBuilder("git", *args).directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $out" }
        return out.trim()
    }
}
