package org.postgresql.client.core;

import java.util.Locale;

/**
 * Conservative detection of top-level commands that invalidate the prepared-statement cache
 * (ADR-0012): SET/RESET touching {@code search_path} (the same SQL resolves different objects
 * under a different search_path), RESET ALL (which resets search_path along with everything
 * else), DISCARD (ALL/PLANS deallocate the server statements the cache points at), and
 * DEALLOCATE ALL (which drops every prepared statement).
 *
 * <p>Deliberately conservative: a false positive costs one re-prepare; the server's own plan
 * revalidation on search_path change (PostgreSQL 9.3+) remains the correctness backstop for what
 * a client cannot see (function SET clauses, set_config() inside queries, SET LOCAL reverted by
 * rollback, trailing statements of a multi-statement simple query).
 */
final class SessionCommands {

    private SessionCommands() {}

    /**
     * Whether {@code sql}'s leading top-level command can invalidate the user-type cache (ADR-0011):
     * a same-connection {@code DROP}/{@code ALTER} of a {@code TYPE} or {@code DOMAIN} can change a
     * cached OID-to-codec mapping (notably {@code ALTER TYPE ... ADD ATTRIBUTE}, which keeps the OID
     * but changes a composite's fields), and {@code DISCARD} is a full session reset. Cross-connection
     * DDL cannot be seen here; a drop-and-recreate gets a new OID (so the stale entry is never queried
     * again), and the residual same-OID case on another connection is only cleared by
     * {@link CoreConnection#reset()} -- documented in {@link TypeCache}.
     */
    static boolean invalidatesTypeCache(String sql) {
        int i = skipTrivia(sql, 0);
        String keyword = word(sql, i);
        return switch (keyword) {
            case "discard" -> true;
            case "drop", "alter" -> {
                String object = word(sql, skipTrivia(sql, i + keyword.length()));
                yield object.equals("type") || object.equals("domain");
            }
            default -> false;
        };
    }

    /** Whether {@code sql}'s leading top-level command can invalidate cached named statements. */
    static boolean invalidatesStatementCache(String sql) {
        int i = skipTrivia(sql, 0);
        String keyword = word(sql, i);
        return switch (keyword) {
            case "discard" -> true;
            case "deallocate" -> deallocatesAll(sql, i + keyword.length());
            case "set", "reset" -> setOrResetTouchesSearchPath(sql, keyword, i);
            default -> false;
        };
    }

    /**
     * DEALLOCATE ALL drops every server statement the cache points at, so the next cached execute
     * would fail 26000 (A12-M10). A DEALLOCATE of a specific name cannot reach a driver-internal
     * statement, so only the ALL form invalidates. The optional PREPARE keyword
     * (DEALLOCATE PREPARE ALL) is accepted for compatibility.
     */
    private static boolean deallocatesAll(String sql, int afterKeyword) {
        int after = skipTrivia(sql, afterKeyword);
        String next = word(sql, after);
        if (next.equals("prepare")) {
            next = word(sql, skipTrivia(sql, after + "prepare".length()));
        }
        return next.equals("all");
    }

    private static boolean setOrResetTouchesSearchPath(String sql, String keyword, int keywordStart) {
        if (sql.toLowerCase(Locale.ROOT).contains("search_path")) {
            return true;
        }
        // RESET ALL resets search_path along with everything else.
        return "reset".equals(keyword) && "all".equals(word(sql, skipTrivia(sql, keywordStart + keyword.length())));
    }

    /** Skips whitespace, line comments, and (nested) block comments starting at {@code i}. */
    private static int skipTrivia(String sql, int i) {
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int depth = 0;
                while (i < n) {
                    if (sql.charAt(i) == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                        depth++;
                        i += 2;
                    } else if (sql.charAt(i) == '*' && i + 1 < n && sql.charAt(i + 1) == '/') {
                        depth--;
                        i += 2;
                        if (depth == 0) {
                            break;
                        }
                    } else {
                        i++;
                    }
                }
            } else {
                return i;
            }
        }
        return i;
    }

    /** The lower-cased identifier-ish word at {@code i}, or "" if none. */
    private static String word(String sql, int i) {
        int j = i;
        while (j < sql.length() && (Character.isLetter(sql.charAt(j)) || sql.charAt(j) == '_')) {
            j++;
        }
        return sql.substring(i, j).toLowerCase(Locale.ROOT);
    }
}
