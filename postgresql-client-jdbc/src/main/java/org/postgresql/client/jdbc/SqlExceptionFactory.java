package org.postgresql.client.jdbc;

import java.sql.SQLException;
import org.postgresql.client.core.PgException;

/**
 * A strategy for turning a core {@link PgException} into a {@link SQLException} at the JDBC boundary.
 *
 * <p>This is the seam behind H3 (N4.1): a layer built on top of the pg-java JDBC driver can install
 * a factory so server errors surface as its own {@link SQLException} subtype. The pgjdbc
 * compatibility driver installs one that produces {@code org.postgresql.util.PSQLException} (carrying
 * a {@code ServerErrorMessage}), so code ported from pgjdbc that does {@code catch (PSQLException)}
 * keeps working. When no factory is installed, the driver's default {@code java.sql} SQLSTATE
 * mapping applies.
 */
@FunctionalInterface
public interface SqlExceptionFactory {

    /** Builds the {@link SQLException} that represents {@code pg} to JDBC callers. */
    SQLException create(PgException pg);
}
