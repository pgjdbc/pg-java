package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Pins the compat module's scope wording (N1.20): the pom description and the module-info doc must
 * describe this module conservatively as a migration aid, not a certified drop-in, matching the
 * README. The wording drifted apart once (pom/module-info said "drop-in" while the README said
 * "migration aid"); this gate keeps the three from diverging again.
 */
class CompatScopeWordingTest {

    private static final String REQUIRED = "migration aid";
    private static final String QUALIFIER = "not a certified drop-in";

    @Test
    void pomDescribesTheModuleConservatively() {
        String pom = read(moduleRoot().resolve("pom.xml"));
        assertTrue(pom.contains(REQUIRED), "pom.xml description must call the module a \"" + REQUIRED + "\"");
        assertTrue(pom.contains(QUALIFIER), "pom.xml description must carry the \"" + QUALIFIER + "\" qualifier");
    }

    @Test
    void moduleInfoDescribesTheModuleConservatively() {
        String moduleInfo = read(moduleRoot().resolve("src/main/java/module-info.java"));
        assertTrue(moduleInfo.contains(REQUIRED), "module-info doc must call the module a \"" + REQUIRED + "\"");
        assertTrue(moduleInfo.contains(QUALIFIER), "module-info doc must carry the \"" + QUALIFIER + "\" qualifier");
    }

    @Test
    void readmeStillAgrees() {
        String readme = read(moduleRoot().getParent().resolve("README.md"));
        assertTrue(readme.contains(REQUIRED), "the top-level README must keep the \"" + REQUIRED + "\" wording");
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Walks up from the working directory to this module's root (the dir with its pom.xml). */
    private static Path moduleRoot() {
        Path dir = Path.of("").toAbsolutePath();
        for (Path candidate = dir; candidate != null; candidate = candidate.getParent()) {
            if (Files.isRegularFile(candidate.resolve("pom.xml"))
                    && Files.isDirectory(candidate.resolve("src/main/java/org/postgresql"))) {
                return candidate;
            }
            if (Files.isDirectory(candidate.resolve("postgresql-client-pgjdbc-compat"))) {
                return candidate.resolve("postgresql-client-pgjdbc-compat");
            }
        }
        throw new IllegalStateException("cannot locate the postgresql-client-pgjdbc-compat module root from " + dir);
    }
}
