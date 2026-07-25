package org.postgresql.client.core;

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
 *
 * <p>Both entry points run on <em>every</em> execute, so the keyword matching is done in place:
 * {@link #wordEnd} finds the word's bounds and {@link #isWord} compares them against a constant
 * with {@code regionMatches}, allocating nothing. Materializing the words instead (substring plus
 * {@code toLowerCase}, as this did) cost roughly four short-lived strings per execute for a result
 * that is {@code false} for every ordinary statement (N5.7).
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
        int start = skipTrivia(sql, 0);
        int end = wordEnd(sql, start);
        if (isWord(sql, start, end, "discard")) {
            return true;
        }
        if (isWord(sql, start, end, "drop") || isWord(sql, start, end, "alter")) {
            int objectStart = skipTrivia(sql, end);
            int objectEnd = wordEnd(sql, objectStart);
            return isWord(sql, objectStart, objectEnd, "type") || isWord(sql, objectStart, objectEnd, "domain");
        }
        return false;
    }

    /** Whether {@code sql}'s leading top-level command can invalidate cached named statements. */
    static boolean invalidatesStatementCache(String sql) {
        int start = skipTrivia(sql, 0);
        int end = wordEnd(sql, start);
        if (isWord(sql, start, end, "discard")) {
            return true;
        }
        if (isWord(sql, start, end, "deallocate")) {
            return deallocatesAll(sql, end);
        }
        boolean reset = isWord(sql, start, end, "reset");
        if (reset || isWord(sql, start, end, "set")) {
            return setOrResetTouchesSearchPath(sql, reset, end);
        }
        return false;
    }

    /**
     * DEALLOCATE ALL drops every server statement the cache points at, so the next cached execute
     * would fail 26000 (A12-M10). A DEALLOCATE of a specific name cannot reach a driver-internal
     * statement, so only the ALL form invalidates. The optional PREPARE keyword
     * (DEALLOCATE PREPARE ALL) is accepted for compatibility.
     */
    private static boolean deallocatesAll(String sql, int afterKeyword) {
        int start = skipTrivia(sql, afterKeyword);
        int end = wordEnd(sql, start);
        if (isWord(sql, start, end, "prepare")) {
            start = skipTrivia(sql, end);
            end = wordEnd(sql, start);
        }
        return isWord(sql, start, end, "all");
    }

    /** Whether a SET/RESET names search_path, or is the RESET ALL that resets it along with the rest. */
    private static boolean setOrResetTouchesSearchPath(String sql, boolean reset, int afterKeyword) {
        if (containsIgnoreCase(sql, "search_path")) {
            return true;
        }
        if (!reset) {
            return false;
        }
        int start = skipTrivia(sql, afterKeyword);
        return isWord(sql, start, wordEnd(sql, start), "all");
    }

    /** Case-insensitive substring search, without lower-casing a copy of the whole statement. */
    private static boolean containsIgnoreCase(String sql, String needle) {
        int limit = sql.length() - needle.length();
        for (int i = 0; i <= limit; i++) {
            if (sql.regionMatches(true, i, needle, 0, needle.length())) {
                return true;
            }
        }
        return false;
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

    /** The exclusive end of the identifier-ish word at {@code i} ({@code i} itself if there is none). */
    private static int wordEnd(String sql, int i) {
        int j = i;
        while (j < sql.length() && (Character.isLetter(sql.charAt(j)) || sql.charAt(j) == '_')) {
            j++;
        }
        return j;
    }

    /** Whether {@code sql[start, end)} is {@code keyword}, ignoring case, without materializing it. */
    private static boolean isWord(String sql, int start, int end, String keyword) {
        return end - start == keyword.length() && sql.regionMatches(true, start, keyword, 0, keyword.length());
    }
}
