package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;

/**
 * Streams a large result set using a server-side cursor (setFetchSize), so the
 * driver fetches in batches rather than materializing everything at once. This
 * exercises the cursor fetch loop and incremental row delivery.
 *
 * <p>Rows are generated with generate_series ({@code --rows}); the fetch batch
 * size comes from {@code --fetch-size} (defaults to 1000 if unset, since a
 * meaningful stream needs a bounded fetch).
 */
public final class StreamWorkload implements Workload {

    private static final int DEFAULT_FETCH = 1000;

    private PreparedStatement ps;

    @Override
    public String name() {
        return "stream";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        // A server-side cursor in pgjdbc requires autoCommit off.
        c.setAutoCommit(false);
        ps = c.prepareStatement("SELECT g FROM generate_series(1, ?) g");
        ps.setFetchSize(ctx.fetchSize > 0 ? ctx.fetchSize : DEFAULT_FETCH);
        ps.setInt(1, ctx.rows);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        int read = 0;
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rs.getLong(1);
                read++;
            }
        }
        // Close the implicit transaction opened for the cursor.
        c.commit();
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
