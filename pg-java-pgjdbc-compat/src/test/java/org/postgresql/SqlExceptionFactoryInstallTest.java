package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.PgServerMessage;
import com.jackdb.pgjava.jdbc.PgExceptionFactories;
import com.jackdb.pgjava.jdbc.SqlExceptionFactory;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;

/**
 * Loading {@code org.postgresql.Driver} must install a {@link SqlExceptionFactory} that turns core
 * server errors into {@link PSQLException}s carrying a {@code ServerErrorMessage} (H3, N4.1), so
 * ported pgjdbc code's {@code catch (PSQLException)} fires and {@code getServerErrorMessage()} works.
 */
class SqlExceptionFactoryInstallTest {

    @Test
    void compatDriverInstallsAPsqlExceptionFactory() throws Exception {
        // Force the compat driver to initialize; its static block installs the factory.
        Class.forName("org.postgresql.Driver");

        SqlExceptionFactory factory = PgExceptionFactories.current();
        assertNotNull(factory, "loading org.postgresql.Driver must install an exception factory");

        PgException serverError = new PgException(new PgServerMessage(
                "ERROR",
                "ERROR",
                "23505",
                "duplicate key value violates unique constraint",
                "Key (id)=(1) exists.",
                null,
                null,
                null,
                null,
                null,
                null,
                "orders",
                null,
                null,
                "orders_pkey",
                null,
                null,
                null));
        SQLException mapped = factory.create(serverError);

        PSQLException psql = assertInstanceOf(PSQLException.class, mapped);
        assertEquals("23505", psql.getSQLState());
        assertNotNull(psql.getServerErrorMessage(), "the PSQLException must carry the server error fields");
        assertEquals("orders_pkey", psql.getServerErrorMessage().getConstraint());
    }
}
