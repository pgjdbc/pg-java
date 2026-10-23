package org.postgresql.client.core.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Resolves a named connection service from a {@code pg_service.conf} file.
 *
 * <p>The file is INI-style: {@code [service-name]} section headers followed by
 * {@code key=value} lines, with {@code #} comments. A service's parameters become
 * connection defaults (libpq behavior).
 */
public final class PgServiceFile {

    private PgServiceFile() {}

    /** Looks up the parameters of {@code serviceName} in service-file content. */
    public static Optional<Map<String, String>> lookup(String content, String serviceName) {
        Map<String, String> params = null;
        boolean inTarget = false;
        for (String rawLine : content.split("\n")) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                String section = line.substring(1, line.length() - 1).strip();
                inTarget = section.equals(serviceName);
                if (inTarget) {
                    params = new LinkedHashMap<>();
                }
                continue;
            }
            if (inTarget && params != null) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    params.put(
                            line.substring(0, eq).strip(),
                            line.substring(eq + 1).strip());
                }
            }
        }
        return Optional.ofNullable(params);
    }

    /** Reads {@code file} (if readable) and looks up the service. */
    public static Optional<Map<String, String>> lookupFile(Path file, String serviceName) {
        if (file == null || !Files.isReadable(file)) {
            return Optional.empty();
        }
        try {
            return lookup(new String(LocalFiles.readRegularFile(file), StandardCharsets.UTF_8), serviceName);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read service file: " + file, e);
        }
    }

    /** The configured service file path: {@code PGSERVICEFILE}, else {@code ~/.pg_service.conf}. */
    public static Path defaultPath(Map<String, String> env) {
        String configured = env.get("PGSERVICEFILE");
        if (configured != null) {
            return Path.of(configured);
        }
        return Path.of(System.getProperty("user.home", "."), ".pg_service.conf");
    }
}
