package org.postgresql.client.core.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Secret;

/**
 * Resolves a password from a libpq {@code .pgpass} file.
 *
 * <p>Each non-comment line is {@code hostname:port:database:username:password}; any of
 * the first four fields may be {@code *} to match anything, and {@code \} escapes a
 * literal {@code :} or {@code \}. The first matching line wins.
 */
public final class PgPassFile {

    private PgPassFile() {}

    /** Looks up a password in {@code .pgpass} file content. */
    public static Optional<Secret> lookup(String content, String host, int port, String database, String user) {
        for (String rawLine : content.split("\n")) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] fields = splitLine(line);
            if (fields == null) {
                continue;
            }
            if (matches(fields[0], host)
                    && matches(fields[1], Integer.toString(port))
                    && matches(fields[2], database)
                    && matches(fields[3], user)) {
                return Optional.of(Secret.of(fields[4].toCharArray()));
            }
        }
        return Optional.empty();
    }

    /** Reads {@code file} (if it exists and is readable) and looks up a password. */
    public static Optional<Secret> lookupFile(Path file, String host, int port, String database, String user) {
        if (file == null || !Files.isReadable(file)) {
            return Optional.empty();
        }
        try {
            return lookup(
                    new String(LocalFiles.readRegularFile(file), StandardCharsets.UTF_8), host, port, database, user);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read pgpass file: " + file, e);
        }
    }

    /** The configured passfile path: {@code PGPASSFILE}, else {@code ~/.pgpass}. */
    public static Path defaultPath(Map<String, String> env) {
        String configured = env.get("PGPASSFILE");
        if (configured != null) {
            return Path.of(configured);
        }
        return Path.of(System.getProperty("user.home", "."), ".pgpass");
    }

    private static boolean matches(String field, String value) {
        return field.equals("*") || field.equals(value);
    }

    private static String @Nullable [] splitLine(String line) {
        String[] out = new String[5];
        StringBuilder current = new StringBuilder();
        int field = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                current.append(line.charAt(++i));
            } else if (c == ':' && field < 4) {
                out[field++] = current.toString();
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (field < 4) {
            return null; // fewer than five fields
        }
        out[4] = current.toString();
        return out;
    }
}
