package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.Row;
import org.postgresql.client.core.ServerVersion;

/**
 * Exercises the system catalogs and the SQL-standard information_schema against a real
 * PostgreSQL, mirroring how a driver and the tools built on it routinely introspect the
 * server: version and identity functions, pg_type/pg_class lookups, information_schema
 * column metadata for a session-local temp table, catalog aggregates, and current_setting
 * round-trips (ADR-0003).
 */
@Timeout(60)
class CatalogIntrospectionIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    @Test
    void versionStringContainsPostgreSQL() {
        try (PgResultStream rs = connection.execute("SELECT version()")) {
            assertTrue(rs.next(), "expected one row");
            String version = rs.currentRow().getString(1);
            assertNotNull(version, "version() must not be null");
            assertTrue(version.contains("PostgreSQL"), "version() should mention PostgreSQL: " + version);
        }
    }

    @Test
    void currentDatabaseAndUser() {
        try (PgResultStream rs = connection.execute("SELECT current_database(), current_user, current_schema()")) {
            assertTrue(rs.next(), "expected one row");
            Row row = rs.currentRow();
            String database = row.getString(1);
            String user = row.getString(2);
            String schema = row.getString(3);
            assertNotNull(database, "current_database() must not be null");
            assertNotNull(user, "current_user must not be null");
            assertNotNull(schema, "current_schema() must not be null");
            assertTrue(!database.isEmpty(), "current_database() must not be empty");
            assertTrue(!user.isEmpty(), "current_user must not be empty");
            assertTrue(!schema.isEmpty(), "current_schema() must not be empty");
        }
    }

    @Test
    void pgTypeLookup() {
        try (PgResultStream rs = connection.execute("SELECT typname FROM pg_type WHERE oid = 23")) {
            assertTrue(rs.next(), "expected one row for oid 23");
            assertEquals("int4", rs.currentRow().getString(1));
        }
        try (PgResultStream rs = connection.execute("SELECT oid FROM pg_type WHERE typname = 'text'")) {
            assertTrue(rs.next(), "expected one row for typname text");
            assertEquals(25L, rs.currentRow().getLong(1));
        }
    }

    @Test
    void informationSchemaColumnsForTempTable() {
        try (PgResultStream rs =
                connection.execute("CREATE TEMP TABLE IF NOT EXISTS intro (id int, name text, created timestamptz)")) {
            // DDL produces no rows; draining the stream completes the command.
        }

        List<String> columnNames = new ArrayList<>();
        List<String> dataTypes = new ArrayList<>();
        try (PgResultStream rs = connection.execute("SELECT column_name, data_type FROM information_schema.columns "
                + "WHERE table_name = 'intro' ORDER BY ordinal_position")) {
            while (rs.next()) {
                Row row = rs.currentRow();
                columnNames.add(row.getString(1));
                dataTypes.add(row.getString(2));
            }
        }

        assertEquals(List.of("id", "name", "created"), columnNames);
        assertEquals("integer", dataTypes.get(0), "data_type of id should be integer");
    }

    @Test
    void pgClassFindsTempTable() {
        try (PgResultStream rs =
                connection.execute("CREATE TEMP TABLE IF NOT EXISTS intro (id int, name text, created timestamptz)")) {
            // DDL produces no rows; draining the stream completes the command.
        }

        try (PgResultStream rs = connection.execute("SELECT relname FROM pg_class WHERE relname = 'intro'")) {
            assertTrue(rs.next(), "expected at least one pg_class row for intro");
            assertEquals("intro", rs.currentRow().getString(1));
        }
    }

    @Test
    void countRowsFromCatalog() {
        try (PgResultStream rs = connection.execute("SELECT count(*) FROM pg_type WHERE typtype = 'b'")) {
            assertTrue(rs.next(), "expected one row");
            Long count = rs.currentRow().getLong(1);
            assertNotNull(count, "count must not be null");
            assertTrue(count > 0, "expected many base types, got " + count);
        }
    }

    @Test
    void currentSettingRoundTrip() {
        try (PgResultStream rs = connection.execute("SELECT current_setting('server_version_num')")) {
            assertTrue(rs.next(), "expected one row");
            String raw = rs.currentRow().getString(1);
            assertNotNull(raw, "server_version_num must not be null");
            int versionNum = Integer.parseInt(raw.trim());
            // The setting must agree with the version the driver derived at connect time,
            // whatever server the matrix is running against.
            assertEquals(
                    serverMajorVersion(),
                    ServerVersion.fromVersionNum(versionNum).major(),
                    "server_version_num should agree with the probed server version, got " + versionNum);
        }
    }
}
