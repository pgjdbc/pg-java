package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;

/**
 * Fetches N rows from the pre-loaded read table and reads every column. This
 * isolates the driver's ResultSet iteration and per-column decode cost; the
 * server work (a bounded sequential scan of an unlogged table) is cheap.
 *
 * <p>Honors {@code --rows} (rows fetched) and {@code --fetch-size} (cursor batch).
 */
public final class SelectRowsWorkload implements Workload {

    private PreparedStatement ps;
    private int rows;

    @Override
    public String name() {
        return "select-rows";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.rows = ctx.rows;
        // autoCommit must be off for a server-side cursor (fetchSize) to apply.
        if (ctx.fetchSize > 0) {
            c.setAutoCommit(false);
        }
        ps = c.prepareStatement("SELECT id, val1, val2, val3 FROM " + SchemaManager.READ_TABLE + " LIMIT ?");
        if (ctx.fetchSize > 0) {
            ps.setFetchSize(ctx.fetchSize);
        }
        ps.setInt(1, rows);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        int read = 0;
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rs.getInt(1);
                rs.getLong(2);
                rs.getString(3);
                rs.getBigDecimal(4);
                read++;
            }
        }
        return read;
    }

    @Override
    public void teardown(Connection c) {
        if (ps != null) {
            try {
                ps.close();
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
