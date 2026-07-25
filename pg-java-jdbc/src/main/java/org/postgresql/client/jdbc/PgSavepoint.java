package org.postgresql.client.jdbc;

import java.sql.SQLException;
import java.sql.Savepoint;

/**
 * A JDBC {@link Savepoint} (C23.11). A named savepoint carries the caller's name; an unnamed one
 * carries a generated id and a derived server identifier. Per the JDBC contract, querying the name
 * of an unnamed savepoint (or the id of a named one) throws.
 */
final class PgSavepoint implements Savepoint {

    private final Integer id;
    private final String name;

    private PgSavepoint(Integer id, String name) {
        this.id = id;
        this.name = name;
    }

    static PgSavepoint named(String name) {
        return new PgSavepoint(null, name);
    }

    static PgSavepoint unnamed(int id) {
        return new PgSavepoint(id, null);
    }

    /** The identifier used in the server-side {@code SAVEPOINT} command. */
    String serverName() {
        return id == null ? name : "JDBC_SAVEPOINT_" + id;
    }

    @Override
    public int getSavepointId() throws SQLException {
        if (id == null) {
            throw new SQLException("this is a named savepoint");
        }
        return id;
    }

    @Override
    public String getSavepointName() throws SQLException {
        if (id != null) {
            throw new SQLException("this is an unnamed savepoint");
        }
        return name;
    }
}
