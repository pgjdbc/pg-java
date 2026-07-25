package org.postgresql.test.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.security.CodeSource;
import java.sql.Connection;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.postgresql.test.TestUtil;

/**
 * Harness-owned identity check: proves the suite is exercising the pg-java compat driver, not a
 * stray real pgjdbc. The init script swaps pgjdbc's main output for the compat uber-jar on the
 * test classpath; if that swap ever silently regressed, every other test would still pass --
 * against the wrong driver. This test runs inside the same JVM and classpath as the rest of the
 * suite and fails loudly on any impostor.
 *
 * <p>This file is NOT part of pgjdbc; the harness injects it through the overlay source dir
 * (see patch-tests.py / harness.init.gradle.kts). It must compile against only the compat
 * uber-jar, the testkit support, and JUnit.
 */
class CompatDriverIdentityTest {

    /** The uber-jar path the init script passes into the test JVM. */
    private static File expectedJar() {
        String path = System.getProperty("compat.uberJar");
        assertNotNull(path, "the harness init script must set -Dcompat.uberJar on the test JVM");
        return canonical(new File(path));
    }

    private static File canonical(File file) {
        try {
            return file.getCanonicalFile();
        } catch (java.io.IOException e) {
            throw new AssertionError("cannot canonicalize " + file, e);
        }
    }

    private static File codeSourceOf(Class<?> klass) {
        CodeSource source = klass.getProtectionDomain().getCodeSource();
        assertNotNull(source, klass + " has no code source (loaded from the boot classpath?)");
        try {
            return canonical(new File(source.getLocation().toURI()));
        } catch (java.net.URISyntaxException e) {
            throw new AssertionError("unexpected code source location " + source.getLocation(), e);
        }
    }

    @Test
    void driverManagerResolvesToTheCompatUberJar() throws Exception {
        java.sql.Driver driver = DriverManager.getDriver("jdbc:postgresql:identitycheck");
        assertEquals("org.postgresql.Driver", driver.getClass().getName());
        assertEquals(
                expectedJar(),
                codeSourceOf(driver.getClass()),
                "org.postgresql.Driver was loaded from somewhere other than the compat uber-jar");
    }

    @Test
    void compatInternalsAreShadedIntoTheSameJar() throws Exception {
        // The pg-java core lives only in our uber-jar; real pgjdbc has no such class.
        Class<?> core = Class.forName("org.postgresql.client.core.CoreConnection");
        assertEquals(
                expectedJar(),
                codeSourceOf(core),
                "org.postgresql.client.core.CoreConnection was loaded from somewhere other than the compat uber-jar");
    }

    @Test
    void realPgjdbcInternalsAreAbsent() {
        // QueryExecutorImpl has shipped in every real pgjdbc binary for two decades and is never
        // part of the compat surface; if it is loadable, a real pgjdbc leaked onto the classpath.
        assertThrows(
                ClassNotFoundException.class,
                () -> Class.forName("org.postgresql.core.v3.QueryExecutorImpl"),
                "a real pgjdbc jar (org.postgresql.core.v3.QueryExecutorImpl) is on the test classpath");
    }

    @Test
    void liveConnectionsAreBackedByThePgJavaCore() throws Exception {
        Class<?> core = Class.forName("org.postgresql.client.core.CoreConnection");
        try (Connection con = TestUtil.openDB()) {
            // Only the pg-java compat driver can unwrap to the pg-java core connection.
            assertTrue(
                    con.isWrapperFor(core),
                    "the connection under test does not wrap a pg-java CoreConnection: " + con);
            Object unwrapped = con.unwrap(core.asSubclass(Object.class));
            assertEquals(
                    expectedJar(),
                    codeSourceOf(unwrapped.getClass()),
                    "the live connection's core is not from the compat uber-jar");
        }
    }
}
