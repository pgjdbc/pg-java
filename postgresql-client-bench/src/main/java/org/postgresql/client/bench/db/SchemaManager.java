package org.postgresql.client.bench.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Creates and drops the benchmark schema. All tables are UNLOGGED so that WAL
 * and fsync are kept out of write workloads -- we are timing the driver, not the
 * storage engine. Operations are idempotent.
 *
 * <p>Two tables are used:
 * <ul>
 *   <li>{@link #READ_TABLE} -- pre-populated by {@link DataLoader}, read by the
 *       select-rows workload.</li>
 *   <li>{@link #WRITE_TABLE} -- target for insert / batch-insert workloads.</li>
 * </ul>
 */
public final class SchemaManager {

    public static final String READ_TABLE = "bench_data";
    public static final String WRITE_TABLE = "bench_ingest";

    private final ConnectionFactory factory;

    public SchemaManager(ConnectionFactory factory) {
        this.factory = factory;
    }

    /** Create both tables if they do not already exist. */
    public void create() throws SQLException {
        try (Connection c = factory.open();
                Statement st = c.createStatement()) {
            st.execute("CREATE UNLOGGED TABLE IF NOT EXISTS " + READ_TABLE + " ("
                    + "id integer PRIMARY KEY, "
                    + "val1 bigint NOT NULL, "
                    + "val2 text NOT NULL, "
                    + "val3 numeric(12,2) NOT NULL)");
            st.execute("CREATE UNLOGGED TABLE IF NOT EXISTS " + WRITE_TABLE + " ("
                    + "id bigserial PRIMARY KEY, "
                    + "val1 bigint NOT NULL, "
                    + "val2 text NOT NULL, "
                    + "ts timestamptz NOT NULL)");
        }
    }

    /** Drop both benchmark tables. */
    public void drop() throws SQLException {
        try (Connection c = factory.open();
                Statement st = c.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + READ_TABLE);
            st.execute("DROP TABLE IF EXISTS " + WRITE_TABLE);
        }
    }

    /**
     * Truncate the write table so a write workload starts from an empty table,
     * making results independent of workload order. No-op when the table does not
     * exist (e.g. a write workload run without {@code --setup}).
     */
    public void resetWriteTable() throws SQLException {
        try (Connection c = factory.open();
                Statement st = c.createStatement()) {
            if (!tableExists(st, WRITE_TABLE)) {
                return;
            }
            st.execute("TRUNCATE TABLE " + WRITE_TABLE);
        }
    }

    /**
     * {@code VACUUM (ANALYZE)} the read table to reclaim dead tuples and refresh
     * statistics after an update/mixed workload bloated it, so the next reader is
     * not skewed. VACUUM cannot run inside a transaction block, so this uses a
     * plain statement on an autocommit connection. No-op when the table is absent.
     */
    public void vacuumReadTable() throws SQLException {
        try (Connection c = factory.open();
                Statement st = c.createStatement()) {
            if (!tableExists(st, READ_TABLE)) {
                return;
            }
            st.execute("VACUUM (ANALYZE) " + READ_TABLE);
        }
    }

    /** True if the given table is visible in the current search_path. */
    private static boolean tableExists(Statement st, String table) throws SQLException {
        try (var rs = st.executeQuery("SELECT to_regclass('" + table + "')")) {
            return rs.next() && rs.getString(1) != null;
        }
    }
}
