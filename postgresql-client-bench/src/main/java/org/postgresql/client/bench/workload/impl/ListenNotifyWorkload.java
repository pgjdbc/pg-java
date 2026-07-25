package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.PgApi;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * Async notifications: the worker {@code LISTEN}s on a channel, then each timed
 * unit fires {@code pg_notify(channel, payload)} and drains the delivered
 * notification with {@code PGConnection.getNotifications()}. This exercises the
 * driver's parameter bind plus its notification receive/decode path -- a
 * protocol feature with no JDBC-standard API. Needs no schema.
 *
 * <p>Notifications are self-delivered on one connection, so exactly one arrives
 * per iteration; the unit is one notify round-trip. {@code getNotifications} is
 * reached reflectively via {@link PgApi} so this works whether the driver is on
 * the classpath or loaded with {@code --driver-jar}.
 */
public final class ListenNotifyWorkload implements Workload {

    private static final String CHANNEL = "bench_notify";

    private PgApi.NotifyHandle notify;
    private PreparedStatement notifyStmt;
    private int textLength;

    @Override
    public String name() {
        return "listen-notify";
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.textLength = ctx.textLength;
        try (Statement st = c.createStatement()) {
            st.execute("LISTEN " + CHANNEL);
        }
        notifyStmt = c.prepareStatement("SELECT pg_notify(?, ?)");
        WorkloadSupport.applyQueryTimeout(notifyStmt, ctx);
        notifyStmt.setString(1, CHANNEL);
        notify = PgApi.notifyHandle(c);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        notifyStmt.setString(2, WorkloadSupport.text(s.random, textLength));
        try (ResultSet rs = notifyStmt.executeQuery()) {
            while (rs.next()) {
                rs.getObject(1);
            }
        }
        // Drain the notification the statement round-trip just delivered.
        notify.poll();
        return 1;
    }

    @Override
    public void teardown(Connection c) {
        if (notifyStmt != null) {
            try {
                notifyStmt.close();
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
