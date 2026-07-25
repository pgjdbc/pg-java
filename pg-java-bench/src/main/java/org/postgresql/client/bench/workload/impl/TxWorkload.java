package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;

/**
 * Measures explicit transaction overhead. With autoCommit off, each unit runs a
 * trivial statement and commits, so the timed cost is dominated by the driver's
 * begin/commit round-trip handling rather than any real work.
 */
public final class TxWorkload implements Workload {

    private PreparedStatement ps;

    @Override
    public String name() {
        return "tx";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        c.setAutoCommit(false);
        ps = c.prepareStatement("SELECT 1");
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rs.getInt(1);
            }
        }
        c.commit();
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
