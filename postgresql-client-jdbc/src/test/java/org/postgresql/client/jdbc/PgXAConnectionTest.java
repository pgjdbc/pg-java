package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import javax.transaction.xa.XAResource;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link PgXAConnection}. */
class PgXAConnectionTest {

    @Test
    void getXAResourceReturnsCachedInstance() throws SQLException {
        PgXAConnection xaConnection = new PgXAConnection(noopConnection());

        XAResource first = xaConnection.getXAResource();
        XAResource second = xaConnection.getXAResource();

        assertNotNull(first);
        assertSame(first, second, "the XAResource should be bound once to the physical connection");
    }

    @Test
    void getXAResourceFailsAfterClose() throws SQLException {
        PgXAConnection xaConnection = new PgXAConnection(noopConnection());
        xaConnection.close();

        assertThrows(SQLException.class, xaConnection::getXAResource);
    }

    /** A do-nothing {@link Connection} proxy; close() and other calls simply return defaults. */
    private static Connection noopConnection() {
        return (Connection) Proxy.newProxyInstance(
                PgXAConnectionTest.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "noopConnection";
                    default -> null;
                });
    }
}
