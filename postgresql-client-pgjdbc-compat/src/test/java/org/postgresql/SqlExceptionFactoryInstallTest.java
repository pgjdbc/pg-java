package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.SQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgServerMessage;
import org.postgresql.client.jdbc.SqlExceptionFactory;
import org.postgresql.client.jdbc.SqlExceptionFactoryRegistry;
import org.postgresql.util.PSQLException;

/**
 * The first compat connection must install a {@link SqlExceptionFactory} that turns core server
 * errors into {@link PSQLException}s carrying a {@code ServerErrorMessage} (H3, N4.1), so ported
 * pgjdbc code's {@code catch (PSQLException)} fires and {@code getServerErrorMessage()} works.
 * Crucially, merely loading the class must NOT install the JVM-global factory, or a native pg-java
 * user would lose their java.sql SQLException subtypes just by having the compat jar present
 * (analysis-013 A12-M13).
 */
class SqlExceptionFactoryInstallTest {

    @BeforeEach
    @AfterEach
    void clearFactory() {
        SqlExceptionFactoryRegistry.reset();
    }

    @Test
    void classLoadAloneDoesNotInstallTheFactory() throws Exception {
        // The static initializer must not install the factory; only a real connection does.
        Class.forName("org.postgresql.Driver");
        assertNull(SqlExceptionFactoryRegistry.current(), "class-load must not install the JVM-global factory");
    }

    @Test
    void theConnectPathInstallsAPsqlExceptionFactory() {
        // connect() installs it on the first compat connection; exercise that install path directly.
        Driver.installExceptionFactory();

        SqlExceptionFactory factory = SqlExceptionFactoryRegistry.current();
        assertNotNull(factory, "the first compat connection must install an exception factory");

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
