package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Enforces the project's ASCII-only source policy (C0.8, N1.8) as a real build gate rather than an
 * unchecked convention: every file under a module's {@code src/} tree, everything under the
 * repository's {@code docs/} tree, and the top-level {@code README.md} must contain only 7-bit
 * ASCII, with no control characters other than tab, newline, and carriage return. This catches
 * smart quotes and em-dashes that slip into Javadoc or docs as well as the stray NUL/control bytes
 * flagged in analysis-002. (The docs/README scope was added per finding-2026-07-15 F4: the policy
 * always claimed "all source, docs, comments" but the gate only scanned {@code src/}.)
 *
 * <p>The scan reads raw bytes (not decoded text), so any byte {@code >= 0x80} is a violation
 * regardless of the platform charset. It runs in the normal {@code test} phase, so a plain
 * {@code mvn test} and {@code mvn clean compile verify} both enforce it. Running from any module, it
 * locates the reactor root and walks every module's sources, so a single test covers the whole tree.
 */
class AsciiSourcePolicyTest {

    @Test
    void allSourceFilesAreAsciiOnly() {
        Path root = reactorRoot();
        List<String> violations = new ArrayList<>();
        List<Path> scanned = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(Files::isRegularFile)
                    .filter(file -> isPolicedFile(root, file))
                    .forEach(file -> {
                        scanned.add(file);
                        collectViolations(root, file, violations);
                    });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // Guard against a silent no-op: if root resolution ever breaks, fail loudly rather than
        // "pass" by scanning nothing.
        assertTrue(
                scanned.size() > 100,
                "expected to scan the source tree, but found only " + scanned.size() + " files under " + root);
        assertTrue(
                violations.isEmpty(),
                () -> "non-ASCII or disallowed control characters in source (ASCII-only policy, N1.8):\n"
                        + String.join("\n", violations));
    }

    /**
     * Any file inside a module {@code src/} directory, under the repository {@code docs/} tree, or
     * the top-level {@code README.md}; build output and git internals are excluded.
     */
    private static boolean isPolicedFile(Path root, Path file) {
        boolean underSrc = false;
        for (Path segment : file) {
            String name = segment.toString();
            if (name.equals("target") || name.equals(".git")) {
                return false;
            }
            if (name.equals("src")) {
                underSrc = true;
            }
        }
        return underSrc || file.equals(root.resolve("README.md")) || file.startsWith(root.resolve("docs"));
    }

    private static void collectViolations(Path root, Path file, List<String> violations) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        int line = 1;
        int col = 0;
        for (byte b : bytes) {
            int c = b & 0xFF;
            if (c == '\n') {
                line++;
                col = 0;
                continue;
            }
            col++;
            boolean allowedControl = c == '\t' || c == '\r';
            boolean printableAscii = c >= 0x20 && c <= 0x7E;
            if (!printableAscii && !allowedControl) {
                violations.add(String.format("  %s:%d:%d  byte 0x%02X", root.relativize(file), line, col, c));
            }
        }
    }

    /** Walks up from the working directory to the reactor root (the dir containing postgresql-client). */
    private static Path reactorRoot() {
        Path dir = Path.of("").toAbsolutePath();
        for (Path candidate = dir; candidate != null; candidate = candidate.getParent()) {
            if (Files.isDirectory(candidate.resolve("postgresql-client"))
                    && Files.isRegularFile(candidate.resolve("pom.xml"))) {
                return candidate;
            }
        }
        // Running inside the module itself (user.dir == postgresql-client): its parent is the root.
        Path parent = dir.getParent();
        if (parent != null && Files.isRegularFile(parent.resolve("pom.xml"))) {
            return parent;
        }
        return dir;
    }
}
