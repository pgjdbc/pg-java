package org.postgresql.client.bench.workload.impl;

import java.io.OutputStream;
import java.sql.Connection;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.PgApi;
import org.postgresql.client.bench.workload.Workload;

/**
 * Bulk export via {@code COPY (SELECT ...) TO STDOUT}, exercising the driver's
 * COPY-out streaming and text encode path. Each timed unit streams {@code --rows}
 * server-synthesized rows through the driver's {@code CopyManager} into a
 * discarding sink and reports the row count as its op total. Needs no schema:
 * rows come from {@code generate_series}.
 *
 * <p>The COPY API is pgjdbc-specific and reached reflectively via {@link PgApi}
 * so this works whether the driver is on the classpath or loaded with
 * {@code --driver-jar}.
 */
public final class CopyOutWorkload implements Workload {

    private PgApi.CopyHandle copy;
    private String copySql;

    @Override
    public String name() {
        return "copy-out";
    }

    @Override
    public boolean isSupportedBy(Connection c) {
        return PgApi.supportsCopy(c);
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        int rows = Math.max(ctx.rows, 1);
        copySql = "COPY (SELECT g, md5(g::text) FROM generate_series(1, " + rows + ") g) TO STDOUT";
        copy = PgApi.copyHandle(c);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        // A discarding sink: we are timing the driver's read/decode of the COPY
        // stream, not what the caller does with the bytes.
        long rows = copy.copyOut(copySql, OutputStream.nullOutputStream());
        return (int) rows;
    }
}
