package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * Concurrent readers and writers in one run. Each timed unit performs either a
 * point read or an insert, chosen per iteration by {@code --read-ratio} (the
 * fraction of ops that are reads). With many worker threads this drives reads
 * and writes against the database at the same time. Requires the schema and
 * loaded read rows (run with --setup --rows N).
 *
 * <p>Latencies for reads and writes are pooled into one histogram; use the
 * dedicated select-by-id / insert workloads when you need them measured apart.
 */
public final class MixedWorkload implements Workload {

    private PreparedStatement read;
    private PreparedStatement write;
    private int rows;
    private double readRatio;
    private int textLength;

    @Override
    public String name() {
        return "mixed";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public boolean dirtiesReadTable() {
        return true;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.rows = Math.max(ctx.rows, 1);
        this.readRatio = ctx.readRatio;
        this.textLength = ctx.textLength;
        read = c.prepareStatement("SELECT id, val1, val2, val3 FROM " + SchemaManager.READ_TABLE + " WHERE id = ?");
        write = c.prepareStatement("INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES (?, ?, ?)");
        WorkloadSupport.applyQueryTimeout(read, ctx);
        WorkloadSupport.applyQueryTimeout(write, ctx);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        if (s.random.nextDouble() < readRatio) {
            read.setInt(1, s.random.nextInt(rows));
            try (ResultSet rs = read.executeQuery()) {
                while (rs.next()) {
                    rs.getInt(1);
                    rs.getLong(2);
                    rs.getString(3);
                    rs.getBigDecimal(4);
                }
            }
        } else {
            write.setLong(1, s.random.nextLong());
            write.setString(2, WorkloadSupport.text(s.random, textLength));
            write.setTimestamp(3, new Timestamp(System.currentTimeMillis()));
            write.executeUpdate();
        }
        return 1;
    }

    @Override
    public void teardown(Connection c) {
        closeQuietly(read);
        closeQuietly(write);
    }

    private static void closeQuietly(PreparedStatement ps) {
        if (ps != null) {
            try {
                ps.close();
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
