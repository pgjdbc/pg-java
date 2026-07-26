package org.postgresql.client.protocol.message;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code CommandComplete} ('C'): a command tag reporting the SQL command and,
 * where applicable, the number of rows it affected.
 *
 * <p>The tag is one of: {@code "INSERT <oid> <rows>"} (oid is usually 0),
 * {@code "<CMD> <rows>"} for SELECT/UPDATE/DELETE/MOVE/FETCH/COPY/MERGE, or a bare
 * command with no count (for example {@code "CREATE TABLE"}, {@code "BEGIN"}). The
 * affected-row count is parsed as a long because large operations can exceed an int.
 */
public final class CommandComplete implements BackendMessage {

    // The overwhelmingly common single-statement completions have a fixed tag, so intern one
    // CommandComplete per tag and match the wire bytes against them before decoding a String. On a
    // hit decode allocates nothing (no tag String, no record, no Parsed); the fallback below keeps
    // the full string parser for every other tag (task 9). INSERT always carries the oid field, so a
    // single-row insert is "INSERT 0 1", not "INSERT 1".
    private static final String[] COMMON_TAGS = {
        "SELECT 1", "SELECT 0", "INSERT 0 1", "UPDATE 1", "DELETE 1", "BEGIN", "COMMIT", "ROLLBACK",
    };
    private static final byte[][] COMMON_TAG_BYTES = commonTagBytes();
    private static final List<CommandComplete> COMMON = commonInstancesList();

    private final String tag;
    // The tag is split once here (it is per-query, not per-row) and reused by every accessor, so a
    // write/batch path reading several fields does not re-split the command tag each call (N5.7 P11).
    private final Parsed parsed;

    public CommandComplete(String tag) {
        this.tag = tag;
        this.parsed = Parsed.of(tag);
    }

    public static CommandComplete decode(PgReadBuffer payload) {
        // The interned tags are ASCII, so a byte-exact match against the wire bytes is a safe
        // equality test; only fall back to allocating a String when none match.
        for (int i = 0; i < COMMON_TAG_BYTES.length; i++) {
            if (payload.consumeCStringIfEquals(COMMON_TAG_BYTES[i])) {
                return COMMON.get(i);
            }
        }
        return new CommandComplete(payload.readCString());
    }

    /** The interned {@link CommandComplete} instances for the common fixed tags. */
    public static List<CommandComplete> commonInstances() {
        return COMMON;
    }

    private static byte[][] commonTagBytes() {
        byte[][] bytes = new byte[COMMON_TAGS.length][];
        for (int i = 0; i < COMMON_TAGS.length; i++) {
            bytes[i] = COMMON_TAGS[i].getBytes(StandardCharsets.UTF_8);
        }
        return bytes;
    }

    private static List<CommandComplete> commonInstancesList() {
        CommandComplete[] instances = new CommandComplete[COMMON_TAGS.length];
        for (int i = 0; i < COMMON_TAGS.length; i++) {
            instances[i] = new CommandComplete(COMMON_TAGS[i]);
        }
        return List.of(instances);
    }

    /** The raw command tag (for example {@code "INSERT 0 3"}, {@code "CREATE TABLE"}). */
    public String tag() {
        return tag;
    }

    /** The command portion of the tag (for example {@code SELECT}, {@code CREATE TABLE}). */
    public String command() {
        return parsed.command;
    }

    /** The affected/returned row count, or -1 if the tag carries no count. */
    public long affectedRows() {
        return parsed.rows;
    }

    /** Whether the tag carries an affected-row count. */
    public boolean hasAffectedRows() {
        return parsed.rows >= 0;
    }

    /** The inserted row's OID for a single-row {@code INSERT} into a table with OIDs, else -1. */
    public long insertOid() {
        return parsed.oid;
    }

    @Override
    public String toString() {
        return "CommandComplete[tag=" + tag + "]";
    }

    private record Parsed(String command, long rows, long oid) {

        // The overwhelmingly common single-row completions match a fixed tag exactly, so map them to
        // shared immutable Parsed instances and skip the split + substring + boxing entirely (N5.7).
        // INSERT always carries the oid field, so a single-row insert is "INSERT 0 1", not "INSERT 1".
        private static final Map<String, Parsed> COMMON = Map.of(
                "INSERT 0 1", new Parsed("INSERT", 1, 0),
                "UPDATE 1", new Parsed("UPDATE", 1, -1),
                "DELETE 1", new Parsed("DELETE", 1, -1),
                "SELECT 1", new Parsed("SELECT", 1, -1));

        static Parsed of(String tag) {
            Parsed common = COMMON.get(tag);
            if (common != null) {
                return common;
            }
            String[] parts = tag.split(" ");
            if (parts.length >= 3 && parts[0].equals("INSERT")) {
                Long oid = tryParseLong(parts[parts.length - 2]);
                Long rows = tryParseLong(parts[parts.length - 1]);
                if (oid != null && rows != null) {
                    return new Parsed("INSERT", rows, oid);
                }
            }
            if (parts.length >= 2) {
                Long rows = tryParseLong(parts[parts.length - 1]);
                if (rows != null) {
                    String last = parts[parts.length - 1];
                    String command =
                            tag.substring(0, tag.length() - last.length()).trim();
                    return new Parsed(command, rows, -1);
                }
            }
            return new Parsed(tag, -1, -1);
        }

        private static @Nullable Long tryParseLong(String s) {
            try {
                return Long.valueOf(s);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}
