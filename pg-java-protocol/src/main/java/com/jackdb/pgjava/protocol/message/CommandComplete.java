package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code CommandComplete} ('C'): a command tag reporting the SQL command and,
 * where applicable, the number of rows it affected.
 *
 * <p>The tag is one of: {@code "INSERT <oid> <rows>"} (oid is usually 0),
 * {@code "<CMD> <rows>"} for SELECT/UPDATE/DELETE/MOVE/FETCH/COPY/MERGE, or a bare
 * command with no count (for example {@code "CREATE TABLE"}, {@code "BEGIN"}). The
 * affected-row count is parsed as a long because large operations can exceed an int.
 */
public record CommandComplete(String tag) implements BackendMessage {

    public static CommandComplete decode(PgReadBuffer payload) {
        return new CommandComplete(payload.readCString());
    }

    /** The command portion of the tag (for example {@code SELECT}, {@code CREATE TABLE}). */
    public String command() {
        return parse().command;
    }

    /** The affected/returned row count, or -1 if the tag carries no count. */
    public long affectedRows() {
        return parse().rows;
    }

    /** Whether the tag carries an affected-row count. */
    public boolean hasAffectedRows() {
        return parse().rows >= 0;
    }

    /** The inserted row's OID for a single-row {@code INSERT} into a table with OIDs, else -1. */
    public long insertOid() {
        return parse().oid;
    }

    private Parsed parse() {
        return Parsed.of(tag);
    }

    private record Parsed(String command, long rows, long oid) {

        static Parsed of(String tag) {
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

        private static Long tryParseLong(String s) {
            try {
                return Long.valueOf(s);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}
