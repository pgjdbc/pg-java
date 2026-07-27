package org.postgresql.client.jdbc;

/**
 * Rendering a name into SQL. An identifier the driver splices into a statement -- a cursor name, a
 * table or column in an updatable result set's generated DML, a schema in {@code search_path} --
 * has to be quoted, or a name that is mixed case, contains a space, or collides with a keyword
 * silently means something else.
 */
final class SqlIdentifiers {

    private SqlIdentifiers() {}

    /** Double-quotes an identifier, doubling any embedded quote. */
    static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }
}
