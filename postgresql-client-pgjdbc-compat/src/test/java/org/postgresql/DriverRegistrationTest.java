package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.sql.SQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

// Mutates the process-global JDBC DriverManager registry (register/deregister), so it
// must not run concurrently with any other class under parallel test execution.
@Isolated
class DriverRegistrationTest {

    @AfterEach
    void ensureRegistered() throws SQLException {
        // Leave the driver registered so other tests in this JVM are unaffected.
        if (!Driver.isRegistered()) {
            Driver.register();
        }
    }

    @Test
    void registeredAfterClassLoad() {
        assertTrue(Driver.isRegistered());
    }

    @Test
    void deregisterThenRegisterRoundTrips() throws SQLException {
        Driver.deregister();
        assertFalse(Driver.isRegistered());
        assertThrows(SQLException.class, () -> DriverManager.getDriver("jdbc:postgresql://localhost/db"));

        Driver.register();
        assertTrue(Driver.isRegistered());
        assertTrue(DriverManager.getDriver("jdbc:postgresql://localhost/db") instanceof Driver);
    }

    @Test
    void registerIsIdempotent() throws SQLException {
        assertTrue(Driver.isRegistered());
        Driver.register(); // no-op
        assertTrue(Driver.isRegistered());
    }
}
