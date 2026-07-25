package org.postgresql.client.bench.workload.impl;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.PgApi;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * Bulk load via {@code COPY ... FROM STDIN}, the PostgreSQL driver's fastest
 * ingest path. Each timed unit streams {@code --batch-size} text-format rows
 * through the driver's {@code CopyManager} and reports that count as its logical
 * op total, so it is directly comparable to {@code batch-insert} (which drives
 * the same rows through {@code addBatch}/{@code executeBatch}). Requires the
 * schema (--setup); rows go into the write table.
 *
 * <p>The COPY API is pgjdbc-specific and reached reflectively via {@link PgApi}
 * so this works whether the driver is on the classpath or loaded with
 * {@code --driver-jar}.
 */
public final class CopyWorkload implements Workload {

    private static final DateTimeFormatter TS_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private final String copySql = "COPY " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) FROM STDIN";

    private PgApi.CopyHandle copy;
    private int batchSize;
    private int textLength;
    private StringBuilder buffer;

    @Override
    public String name() {
        return "copy";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public boolean isSupportedBy(Connection c) {
        return PgApi.supportsCopy(c);
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.batchSize = ctx.batchSize;
        this.textLength = ctx.textLength;
        // Rough sizing: bigint + text + timestamp + delimiters per row.
        this.buffer = new StringBuilder(batchSize * (textLength + 48));
        this.copy = PgApi.copyHandle(c);
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        String ts = TS_FORMAT.format(Instant.ofEpochMilli(System.currentTimeMillis()));
        StringBuilder b = buffer;
        b.setLength(0);
        for (int i = 0; i < batchSize; i++) {
            b.append(s.random.nextLong())
                    .append('\t')
                    .append(WorkloadSupport.text(s.random, textLength))
                    .append('\t')
                    .append(ts)
                    .append('\n');
        }
        byte[] bytes = b.toString().getBytes(StandardCharsets.UTF_8);
        copy.copyIn(copySql, new ByteArrayInputStream(bytes));
        return batchSize;
    }
}
