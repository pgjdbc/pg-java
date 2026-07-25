package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;

/**
 * Minimal round-trip latency: a prepared {@code SELECT 1}. The server work is
 * negligible, so this isolates the driver's protocol send/receive overhead.
 * The statement is prepared once per worker and reused.
 */
public final class Select1Workload implements Workload {

    private PreparedStatement ps;

    @Override
    public String name() {
        return "select-1";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        ps = c.prepareStatement("SELECT 1");
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rs.getInt(1);
            }
        }
        return 1;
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
