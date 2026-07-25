package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Makes {@code docs/api-surface.md} the enforced public-API contract of ADR-0020 rather than a
 * document that drifts. Three things must agree: the types actually exported from this module, the
 * manifest's Stable/Experimental/pending-relocation lists, and the {@link Experimental} annotations.
 *
 * <p>ADR-0020 section 4 asks for a binary-compatibility gate (revapi/japicmp) diffing against the last
 * release. There is no last release -- nothing is published yet -- so that gate has nothing to diff
 * and cannot be the pre-1.0 mechanism. This is: it catches the thing that actually happens now, which
 * is a new {@code public} type quietly joining the surface because it was convenient. Adding one
 * fails the build until someone writes down which tier it is. The revapi gate becomes useful at the
 * first release and is tracked separately (N7.1/N7.3).
 *
 * <p>Deliberately reflective over the compiled classes, not a source scan: the surface is what the
 * module system actually exports, and a nested or generated public type counts just as much as one
 * with its own file.
 */
class ApiSurfaceManifestTest {

    /** The unqualified-export packages of this module (module-info), scanned for public types. */
    private static final List<String> EXPORTED_PACKAGES = List.of(
            "org.postgresql.client.core",
            "org.postgresql.client.core.auth",
            "org.postgresql.client.core.codec",
            "org.postgresql.client.core.transport");

    private static final Path MANIFEST = Path.of("docs/api-surface.md");

    @Test
    void everyExportedTypeIsClassifiedInTheManifest() {
        Manifest manifest = Manifest.parse();
        Set<String> exported = exportedPublicTypes();

        assertTrue(exported.size() > 50, "expected to find the exported surface, found " + exported.size());

        Set<String> unclassified = new TreeSet<>(exported);
        unclassified.removeAll(manifest.stable);
        unclassified.removeAll(manifest.experimental);
        unclassified.removeAll(manifest.pendingRelocation);
        assertTrue(
                unclassified.isEmpty(),
                () -> "public types exported with no tier in docs/api-surface.md (ADR-0020: absence "
                        + "means Internal, so either classify them or stop exporting them):\n  "
                        + String.join("\n  ", unclassified));
    }

    @Test
    void theManifestDoesNotListTypesThatAreGone() {
        Manifest manifest = Manifest.parse();
        Set<String> exported = exportedPublicTypes();

        Set<String> listed = new TreeSet<>();
        listed.addAll(manifest.stable);
        listed.addAll(manifest.experimental);
        listed.addAll(manifest.pendingRelocation);
        listed.removeAll(exported);
        assertTrue(
                listed.isEmpty(),
                () -> "docs/api-surface.md names types that are no longer exported (renamed, moved, or "
                        + "deleted -- update the manifest in the same change):\n  " + String.join("\n  ", listed));
    }

    /**
     * The {@link Experimental} annotation and the manifest must say the same thing. A Stable type
     * carrying the marker would promise and disclaim at once; an Experimental type without it looks
     * Stable everywhere a reader actually looks (javadoc, IDE).
     */
    @Test
    void theExperimentalAnnotationAgreesWithTheManifest() {
        Manifest manifest = Manifest.parse();
        List<String> disagreements = new ArrayList<>();
        for (Class<?> type : exportedClasses()) {
            String name = type.getSimpleName();
            boolean annotated = type.isAnnotationPresent(Experimental.class);
            if (manifest.experimental.contains(name) && !annotated) {
                disagreements.add("  " + name + ": manifest says Experimental, type is not @Experimental");
            }
            if (manifest.stable.contains(name) && annotated) {
                disagreements.add("  " + name + ": manifest says Stable, type is @Experimental");
            }
        }
        assertTrue(
                disagreements.isEmpty(),
                () -> "tier markers disagree with the manifest:\n" + String.join("\n", disagreements));
    }

    /** Every public type in an exported package, by simple name. */
    private static Set<String> exportedPublicTypes() {
        Set<String> names = new TreeSet<>();
        for (Class<?> type : exportedClasses()) {
            names.add(type.getSimpleName());
        }
        return names;
    }

    private static List<Class<?>> exportedClasses() {
        List<Class<?>> classes = new ArrayList<>();
        Path classesDir = reactorRoot().resolve("postgresql-client/target/classes");
        for (String pkg : EXPORTED_PACKAGES) {
            Path dir = classesDir.resolve(pkg.replace('.', '/'));
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.list(dir)) {
                files.filter(f -> f.toString().endsWith(".class"))
                        .map(f -> f.getFileName().toString())
                        .map(f -> f.substring(0, f.length() - ".class".length()))
                        // Nested types are surface only through their enclosing type, which is
                        // classified on its own; anonymous/synthetic ones are never surface.
                        .filter(simple -> simple.indexOf('$') < 0)
                        .filter(simple -> !simple.equals("package-info"))
                        .map(simple -> loadClass(pkg + "." + simple))
                        .filter(c -> c != null && Modifier.isPublic(c.getModifiers()))
                        .forEach(classes::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return classes;
    }

    private static Class<?> loadClass(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    /** The three name sets the manifest declares, read straight out of the markdown. */
    private record Manifest(Set<String> stable, Set<String> experimental, Set<String> pendingRelocation) {

        private static final Pattern NAME = Pattern.compile("`([A-Z][A-Za-z0-9_]*)`");

        /** A line that is nothing but backticked names, separators and a terminator: a name list. */
        private static final Pattern NAME_LIST = Pattern.compile("\\s*(`[A-Z][A-Za-z0-9_]*`[,\\s]*)+\\.?\\s*");

        /**
         * Extracts the entries a manifest section declares, which is narrower than "every backticked
         * capitalised word in it": a table row's later columns explain the entry and name other types
         * freely ({@code `PgNotification` | `LISTEN`/`NOTIFY` payloads}), and prose does the same. So
         * a table row contributes only its first name, and a non-table line contributes names only if
         * the whole line is a name list.
         */
        private static Set<String> namesIn(String section) {
            Set<String> names = new LinkedHashSet<>();
            for (String line : section.split("\n")) {
                String trimmed = line.strip();
                if (trimmed.startsWith("|")) {
                    Matcher row = NAME.matcher(trimmed);
                    if (row.find()) {
                        names.add(row.group(1));
                    }
                } else if (NAME_LIST.matcher(line).matches()) {
                    Matcher list = NAME.matcher(line);
                    while (list.find()) {
                        names.add(list.group(1));
                    }
                }
            }
            return names;
        }

        static Manifest parse() {
            String text;
            try {
                text = Files.readString(reactorRoot().resolve(MANIFEST));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return new Manifest(
                    names(text, "## Stable", "## Experimental"),
                    names(text, "## Experimental", "## Changing this file"),
                    names(text, "## Pending relocation", "## Stable"));
        }

        private static Set<String> names(String text, String from, String to) {
            int start = text.indexOf(from);
            int end = text.indexOf(to);
            if (start < 0 || end < 0 || end < start) {
                throw new IllegalStateException("docs/api-surface.md is missing the section " + from + " .. " + to);
            }
            return namesIn(text.substring(start, end));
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
