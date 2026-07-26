package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.postgresql.core.BaseConnection;
import org.postgresql.core.ServerVersion;

/**
 * {@code haveMinimumServerVersion} is how ported code gates a feature on the server it is talking
 * to. The comparison is on the numeric XXYYZZ form, which is what makes the pre-10 two-part scheme
 * and the modern one-part scheme order correctly against each other.
 */
class ServerVersionGateCompatIT extends AbstractCompatPostgresIT {

    @Test
    void gatesOnTheConnectedServersVersion() throws SQLException {
        try (Connection con = connect()) {
            BaseConnection pg = con.unwrap(BaseConnection.class);
            int major = con.getMetaData().getDatabaseMajorVersion();

            // Every server the suite runs against is at least 9.1, and none is from the future.
            assertTrue(pg.haveMinimumServerVersion(ServerVersion.v9_1));
            assertTrue(pg.haveMinimumServerVersion(90100));
            assertFalse(pg.haveMinimumServerVersion((major + 1) * 10000));

            // Its own major version is a lower bound it meets, and the next one is not.
            assertTrue(pg.haveMinimumServerVersion(major * 10000));
        }
    }

    /** The Version overload and the int overload are the same comparison. */
    @Test
    void bothOverloadsAgree() throws SQLException {
        try (Connection con = connect()) {
            BaseConnection pg = con.unwrap(BaseConnection.class);
            for (ServerVersion version : ServerVersion.values()) {
                assertTrue(
                        pg.haveMinimumServerVersion(version) == pg.haveMinimumServerVersion(version.getVersionNum()),
                        () -> "overloads disagree for " + version);
            }
        }
    }
}
