package org.postgresql.jdbc2.optional;

import org.postgresql.ds.PGConnectionPoolDataSource;

/**
 * pgjdbc-compatible legacy alias for {@link PGConnectionPoolDataSource} (N4.3). pgjdbc has shipped
 * this deprecated subclass since the classes moved to {@code org.postgresql.ds}, and old JNDI and
 * app-server configurations still reference it by name, so a drop-in replacement must too.
 *
 * @deprecated use {@link PGConnectionPoolDataSource}
 */
@Deprecated
public class ConnectionPool extends PGConnectionPoolDataSource {

    /** Serialization identity; see the superclass. */
    private static final long serialVersionUID = 1L;

    /** Public no-arg constructor, required by the DataSource contract. */
    public ConnectionPool() {}
}
