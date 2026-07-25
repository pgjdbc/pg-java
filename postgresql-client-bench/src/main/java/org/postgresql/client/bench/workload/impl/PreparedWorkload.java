package org.postgresql.client.bench.workload.impl;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;

/**
 * Repeatedly executes a parameterized query through a reused PreparedStatement
 * so that, once the driver's prepare threshold is crossed, it switches to a
 * server-side prepared statement. Measures the steady-state reuse path.
 *
 * <p>The pgjdbc {@code prepareThreshold} is applied reflectively (via
 * {@code org.postgresql.PGStatement#setPrepareThreshold}) so this workload does
 * not hard-depend on the driver classes -- the driver is loaded externally and
 * may not be pgjdbc.
 */
public final class PreparedWorkload implements Workload {

    private PreparedStatement ps;

    @Override
    public String name() {
        return "prepared";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        ps = c.prepareStatement("SELECT ?::bigint AS n");
        applyPrepareThreshold(ps, ctx.prepareThreshold);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        ps.setLong(1, s.random.nextLong());
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rs.getLong(1);
            }
        }
        return 1;
    }

    private static void applyPrepareThreshold(PreparedStatement ps, int threshold) {
        try {
            Method m = ps.getClass().getMethod("setPrepareThreshold", int.class);
            m.invoke(ps, threshold);
        } catch (ReflectiveOperationException ignored) {
            // Driver does not expose setPrepareThreshold; leave at its default.
        }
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
