package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Enforces ADR-0001's non-pinning rule at the source level: no shipped module may use
 * {@code synchronized}. A monitor held across a blocking I/O call pins the calling virtual thread to
 * its carrier, and the driver's whole concurrency story ({@code ReentrantLock}, no thread-locals on
 * hot paths) rests on that never happening.
 *
 * <p>This is a static gate, deliberately, because the dynamic one cannot carry the rule on its own.
 * {@code VirtualThreadPinningIT} needs Docker, only exercises the workload it happens to drive, and
 * -- since JEP 491 (Java 24) -- would report no pinning for {@code synchronized} at all, so on a
 * modern JDK it passes whether or not the rule is being followed. Scanning the source holds on every
 * JDK, in a plain {@code mvn test}, for every line of shipped code. It found the real thing: a
 * compat catalog lookup that ran a network round trip inside a monitor
 * ({@code HstoreSupport.resolve}/{@code typeForOid}).
 *
 * <p>The gate is broader than the rule -- it bans the keyword outright rather than trying to decide
 * which monitors happen to span I/O today, because that judgement does not survive a later edit
 * inside the guarded block. Uses with no I/O beneath them are listed in {@link #ALLOWED} with the
 * reason, so adding one is a deliberate act with a review trail.
 */
class NoSynchronizedSourcePolicyTest {

    /** The shipped modules; the bench/coverage/native-smoke modules are build-only and unpoliced. */
    private static final List<String> SHIPPED_MODULES = List.of(
            "postgresql-client-protocol",
            "postgresql-client",
            "postgresql-client-jdbc",
            "postgresql-client-pgjdbc-compat");

    /**
     * Files permitted to use {@code synchronized}, each because nothing under the monitor can block
     * on I/O:
     *
     * <ul>
     *   <li>{@code PgDriver} -- {@code register}/{@code deregister} guard the one-shot
     *       {@link java.sql.DriverManager} registration. Pure in-memory bookkeeping, called at most
     *       twice per class-loader, never from a query path.
     * </ul>
     */
    private static final Set<String> ALLOWED = Set.of("PgDriver.java");

    private static final Pattern KEYWORD = Pattern.compile("\\bsynchronized\\b");

    @Test
    void shippedModulesDoNotUseSynchronized() {
        Path root = reactorRoot();
        List<String> violations = new ArrayList<>();
        List<Path> scanned = new ArrayList<>();
        for (String module : SHIPPED_MODULES) {
            Path sources = root.resolve(module).resolve("src/main/java");
            try (Stream<Path> files = Files.walk(sources)) {
                files.filter(Files::isRegularFile)
                        .filter(file -> file.toString().endsWith(".java"))
                        .forEach(file -> {
                            scanned.add(file);
                            if (!ALLOWED.contains(file.getFileName().toString())) {
                                collectViolations(root, file, violations);
                            }
                        });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        // Guard against a silent no-op: if module resolution ever breaks, fail loudly rather than
        // "pass" by scanning nothing.
        assertTrue(
                scanned.size() > 100,
                "expected to scan the shipped sources, but found only " + scanned.size() + " files under " + root);
        assertTrue(
                violations.isEmpty(),
                () -> "`synchronized` in a shipped module pins virtual threads if it ever spans I/O"
                        + " (ADR-0001). Use a ReentrantLock, or add the file to ALLOWED with the reason:\n"
                        + String.join("\n", violations));
    }

    private static void collectViolations(Path root, Path file, List<String> violations) {
        String source;
        try {
            source = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // Blank out comments and string/char literals first: the word appears often in Javadoc
        // explaining why it is NOT used, and a match there is not a violation.
        Matcher matcher = KEYWORD.matcher(blankOutCommentsAndLiterals(source));
        while (matcher.find()) {
            int line = 1;
            for (int i = 0; i < matcher.start(); i++) {
                if (source.charAt(i) == '\n') {
                    line++;
                }
            }
            violations.add("  " + root.relativize(file) + ":" + line);
        }
    }

    /**
     * Replaces the body of every comment, string literal, text block, and char literal with spaces,
     * preserving offsets so reported line numbers still match the original source.
     */
    private static String blankOutCommentsAndLiterals(String source) {
        char[] out = source.toCharArray();
        int n = out.length;
        int i = 0;
        while (i < n) {
            char c = out[i];
            if (c == '/' && i + 1 < n && out[i + 1] == '/') {
                for (i += 2; i < n && out[i] != '\n'; i++) {
                    out[i] = ' ';
                }
            } else if (c == '/' && i + 1 < n && out[i + 1] == '*') {
                i += 2;
                while (i < n && !(out[i] == '*' && i + 1 < n && out[i + 1] == '/')) {
                    if (out[i] != '\n') {
                        out[i] = ' ';
                    }
                    i++;
                }
                i = Math.min(i + 2, n);
            } else if (c == '"' && i + 2 < n && out[i + 1] == '"' && out[i + 2] == '"') {
                i += 3;
                while (i < n && !(out[i] == '"' && i + 2 < n && out[i + 1] == '"' && out[i + 2] == '"')) {
                    if (out[i] != '\n') {
                        out[i] = ' ';
                    }
                    i++;
                }
                i = Math.min(i + 3, n);
            } else if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < n && out[i] != quote && out[i] != '\n') {
                    if (out[i] == '\\' && i + 1 < n) {
                        out[i] = ' ';
                        i++;
                    }
                    out[i] = ' ';
                    i++;
                }
                i++;
            } else {
                i++;
            }
        }
        return new String(out);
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
        Path parent = dir.getParent();
        if (parent != null && Files.isRegularFile(parent.resolve("pom.xml"))) {
            return parent;
        }
        return dir;
    }
}
