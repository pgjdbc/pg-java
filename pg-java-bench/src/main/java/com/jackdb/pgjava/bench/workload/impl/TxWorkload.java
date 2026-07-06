package com.jackdb.pgjava.bench.workload.impl;

import com.jackdb.pgjava.bench.core.BenchmarkContext;
import com.jackdb.pgjava.bench.core.ThreadState;
import com.jackdb.pgjava.bench.workload.Workload;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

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
