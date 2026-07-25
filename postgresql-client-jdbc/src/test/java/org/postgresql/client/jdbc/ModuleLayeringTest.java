package org.postgresql.client.jdbc;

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
 * ADR-0002 layering guard, enforced as a build gate. The JDBC and pgjdbc-compat modules depend on
 * core and must never import the protocol module directly -- they reach protocol only transitively
 * through core ({@code requires transitive org.postgresql.client.protocol}), so the module system does
 * not forbid a stray {@code import org.postgresql.client.protocol.*} and a compile still succeeds. That
 * is exactly the drift analysis-013 F7 caught after N4.4 had been checked off (jdbc imported
 * protocol.Oids, compat imported protocol.message.BackendKeyData). This test fails if a direct
 * protocol import reappears in either module's main sources.
 */
class ModuleLayeringTest {

    /** Modules that may use protocol only via core, keyed by their reactor-relative source root. */
    private static final List<String> GUARDED_MODULES =
            List.of("postgresql-client-jdbc/src/main/java", "postgresql-client-pgjdbc-compat/src/main/java");

    private static final String BANNED_IMPORT_PREFIX = "import org.postgresql.client.protocol";

    @Test
    void jdbcAndCompatDoNotImportProtocolDirectly() {
        Path root = reactorRoot();
        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        for (String module : GUARDED_MODULES) {
            Path sources = root.resolve(module);
            if (!Files.isDirectory(sources)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(sources)) {
                for (Path file : (Iterable<Path>) files.filter(ModuleLayeringTest::isJavaFile)::iterator) {
                    scanned++;
                    collectOffenders(root, file, offenders);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        // Guard against a silent no-op if root resolution ever breaks.
        assertTrue(scanned > 20, "expected to scan the guarded modules, but found only " + scanned + " files");
        assertTrue(
                offenders.isEmpty(),
                () -> "jdbc/compat must not import the protocol module directly (ADR-0002, analysis-013 F7):\n"
                        + String.join("\n", offenders));
    }

    private static boolean isJavaFile(Path file) {
        return Files.isRegularFile(file) && file.toString().endsWith(".java");
    }

    private static void collectOffenders(Path root, Path file, List<String> offenders) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).strip().startsWith(BANNED_IMPORT_PREFIX)) {
                offenders.add("  " + root.relativize(file) + ":" + (i + 1) + "  "
                        + lines.get(i).strip());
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
        Path parent = dir.getParent();
        if (parent != null && Files.isRegularFile(parent.resolve("pom.xml"))) {
            return parent;
        }
        return dir;
    }
}
