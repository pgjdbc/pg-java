package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.db.PgApi;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * pg-java's native pipelining API (ADR-0019): each timed unit queues
 * {@code --statements-per-tx} inserts and one Sync as a single pipeline section -- one implicit
 * transaction, one network round trip -- then reads the update counts. The same logical work as
 * {@code fat-tx} (K inserts committed together), which pays a round trip per statement; comparing
 * the two isolates the pipelining win. One unit equals one transaction.
 *
 * <p>Native-only: pgjdbc has no equivalent API, so the runner skips it there (the pgjdbc
 * comparison column for this capability is {@code fat-tx} itself). Requires the schema (--setup).
 */
public final class PipelineWorkload implements Workload {

    private PgApi.PipelineHandle pipeline;
    private String insertSql;
    private Object[] handles;
    private int statementsPerTx;
    private int textLength;

    @Override
    public String name() {
        return "pipeline-tx";
    }

    @Override
    public boolean usesWriteTable() {
        return true;
    }

    @Override
    public boolean isSupportedBy(Connection c) {
        return PgApi.supportsPipeline(c);
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.statementsPerTx = Math.max(ctx.statementsPerTx, 1);
        this.textLength = ctx.textLength;
        this.pipeline = PgApi.pipelineHandle(c);
        this.insertSql = "INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES ($1, $2, $3)";
        this.handles = new Object[statementsPerTx];
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        OffsetDateTime now = OffsetDateTime.now();
        Object p = pipeline.open();
        try {
            for (int i = 0; i < statementsPerTx; i++) {
                handles[i] = pipeline.queue(
                        p, insertSql, List.of(s.random.nextLong(), WorkloadSupport.text(s.random, textLength), now));
            }
            pipeline.sync(p);
            for (int i = 0; i < statementsPerTx; i++) {
                pipeline.readCount(handles[i]);
                handles[i] = null;
            }
        } finally {
            pipeline.close(p);
        }
        return 1;
    }
}
