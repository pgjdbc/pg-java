/*
 * T5/T5a: Gradle init script that swaps our compat driver in for pgjdbc's own
 * :pgjdbc (Gradle name :postgresql) main output, replaces the shared test-support
 * (testkit) with the harness's slimmed version, and excludes the internal-
 * referencing test files the classifier flagged -- all without editing a single
 * file in the pgjdbc checkout.
 *
 * See docs/plans/test-vs-pgjdbc.md. Written in Kotlin DSL to match pgjdbc's build
 * idiom; it lives only in the ephemeral harness and never enters our Maven build.
 *
 * Inputs are passed as -D system properties:
 *   compat.uberJar      path to the compat uber-jar (owns org.postgresql.*)
 *   compat.slimSupport  path to the slimmed test-support srcDir (from slim-support.py)
 *   compat.excludes     path to exclude.txt (ant-style test paths, one per line)
 *   compat.testOverlay  optional path to the patched-test overlay srcDir (patch-tests.py);
 *                       overlay copies replace the checkout originals at the same
 *                       relative paths
 *   compat.slf4jBinding optional path to an slf4j binding jar for the test runtime
 *
 * pgjdbc's build maps the Gradle project ":postgresql" to the directory "pgjdbc",
 * and keeps its shared test support in the ":testkit" module. We rewire both:
 *   :testkit    -> compile the SLIMMED support against the uber-jar, not :postgresql
 *   :postgresql -> drop main output from the test classpath, add the uber-jar,
 *                  and exclude the internal-referencing test files
 */

import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test

fun requiredProp(key: String): String =
    System.getProperty(key) ?: throw GradleException("harness.init: missing -D$key")

val uberJar = File(requiredProp("compat.uberJar"))
val slimDir = File(requiredProp("compat.slimSupport"))
val excludeFile = File(requiredProp("compat.excludes"))
val overlayDir = System.getProperty("compat.testOverlay")?.let { File(it) }?.takeIf { it.isDirectory }
val slf4jBinding = System.getProperty("compat.slf4jBinding")?.let { File(it) }

if (!uberJar.isFile) throw GradleException("harness.init: compat uber-jar not found: $uberJar")
if (!slimDir.isDirectory) throw GradleException("harness.init: slim support dir not found: $slimDir")

val excludePatterns: List<String> =
    if (excludeFile.isFile) {
        excludeFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }
    } else {
        emptyList()
    }

// True for a path that is a pgjdbc project's own compiled main output. We route the
// test/testkit compilation around it and onto the compat uber-jar instead, so only
// one org.postgresql.* (ours) is ever on the classpath.
fun isPgjdbcMainOutput(f: File): Boolean {
    val p = f.path
    val sep = File.separator
    return p.contains("${sep}pgjdbc${sep}build${sep}") &&
        (p.contains("${sep}classes${sep}java${sep}main") || p.contains("${sep}resources${sep}main"))
}

fun FileCollection.withoutPgjdbcMain(): FileCollection = filter { !isPgjdbcMainOutput(it) }

allprojects {
    pluginManager.withPlugin("java") {
        afterEvaluate {
            val sourceSets = extensions.getByType(SourceSetContainer::class.java)
            when (project.name) {
                "testkit" -> {
                    // Compile the harness's slimmed support instead of the checkout's, and
                    // against the compat uber-jar instead of pgjdbc's main output.
                    val main = sourceSets.getByName("main")
                    main.java.setSrcDirs(listOf(slimDir))
                    main.compileClasspath = files(uberJar) + main.compileClasspath.withoutPgjdbcMain()
                    logger.lifecycle("harness.init: :testkit sources -> $slimDir (compiled against compat uber-jar)")
                }
                "postgresql" -> {
                    val test = sourceSets.getByName("test")
                    // Swap pgjdbc's main output for the compat uber-jar on the test classpath.
                    test.compileClasspath = files(uberJar) + test.compileClasspath.withoutPgjdbcMain()
                    test.runtimeClasspath =
                        files(uberJar) + test.runtimeClasspath.withoutPgjdbcMain() +
                        (slf4jBinding?.let { files(it) } ?: files())
                    // Exclude the internal-referencing test files so compileTestJava succeeds.
                    if (excludePatterns.isNotEmpty()) {
                        test.java.exclude(excludePatterns)
                        logger.lifecycle("harness.init: :postgresql excluding ${excludePatterns.size} internal test file(s)")
                    }
                    // Patched-test overlay (T-overlay): compile the harness's neutralized copy of
                    // each curated file instead of the checkout original. A pattern exclude would
                    // hit both copies (same relative path), so the original is excluded by
                    // absolute location instead.
                    if (overlayDir != null) {
                        val overlaid: Set<String> = overlayDir.walkTopDown()
                            .filter { it.isFile && it.extension == "java" }
                            .map { it.relativeTo(overlayDir).path.replace(File.separatorChar, '/') }
                            .toSet()
                        test.java.srcDir(overlayDir)
                        test.java.exclude { element ->
                            !element.isDirectory &&
                                !element.file.absolutePath.startsWith(overlayDir.absolutePath) &&
                                overlaid.contains(element.relativePath.pathString)
                        }
                        logger.lifecycle("harness.init: :postgresql overlaying ${overlaid.size} patched test file(s) from $overlayDir")
                    }
                    logger.lifecycle("harness.init: :postgresql test classpath -> compat uber-jar (pgjdbc main dropped)")

                    // pgjdbc caches nothing test-related; make sure our rewiring is not
                    // masked by a stale up-to-date check.
                    tasks.withType(Test::class.java).configureEach {
                        outputs.upToDateWhen { false }
                        // Hang backstop: a driver bug once left a test blocked in a socket read
                        // that neither JUnit's TimeoutExtension nor thread interrupts could
                        // unblock, stalling the suite indefinitely. A task-level timeout kills
                        // the worker JVM outright; the whole suite normally finishes well inside
                        // this bound.
                        timeout.set(java.time.Duration.ofMinutes(40))
                        // CRITICAL: rewire the TASK classpath, not just the source set. The
                        // jvm-test-suite plugin captured sourceSet.runtimeClasspath by object
                        // reference at configuration time, so replacing the source set property
                        // above does NOT reach this task -- the identity guard below caught the
                        // suite silently running against pgjdbc's own main classes.
                        classpath = files(uberJar) + classpath.withoutPgjdbcMain() +
                            (slf4jBinding?.let { files(it) } ?: files())
                        // The harness-owned identity test (overlay) verifies at run time that
                        // this exact jar is what the JVM loaded org.postgresql.* from.
                        systemProperty("compat.uberJar", uberJar.absolutePath)
                        // Static guard: exactly one classpath entry may provide
                        // org.postgresql.Driver, and it must be the compat uber-jar. A leaked
                        // pgjdbc main output (or a dropped uber-jar) would otherwise let the
                        // whole suite pass vacuously against the wrong driver.
                        doFirst {
                            val providers = classpath.files.filter { entry ->
                                when {
                                    entry.isDirectory -> File(entry, "org/postgresql/Driver.class").isFile
                                    entry.isFile && entry.extension == "jar" ->
                                        java.util.zip.ZipFile(entry).use { it.getEntry("org/postgresql/Driver.class") != null }
                                    else -> false
                                }
                            }
                            if (providers != listOf(uberJar)) {
                                throw GradleException(
                                    "harness.init: org.postgresql.Driver providers on the test classpath must be " +
                                        "exactly the compat uber-jar ($uberJar) but were: $providers"
                                )
                            }
                            logger.lifecycle("harness.init: driver-identity guard OK (org.postgresql.Driver only in $uberJar)")
                        }
                    }
                }
            }
        }
    }
}
