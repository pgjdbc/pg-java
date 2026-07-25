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
 * A heterogeneous pipeline section: each timed unit pipelines {@code --batch-size} entries rotating
 * INSERT (write table) / SELECT (read-table point lookup) / UPDATE (read-table point update), with
 * one {@link #sync} per {@code --batch-execute-every} chunk. This is the general pipelining API's
 * headline shape -- reads and writes interleaved in one implicit transaction and one round trip --
 * which neither the JDBC batch APIs (single-statement-shape only) nor the count-only pipeline legs
 * exercise: a row-returning SELECT sits between row-count statements in the same committed section.
 *
 * <p>Native-only: the pipeline API has no pgjdbc equivalent, so the runner skips it there. One unit
 * performs {@code --batch-size} operations and reports that as its logical op total. Writes the
 * write table and mutates the read table, so requires the schema and the read rows
 * (run with --setup --rows N).
 *
 * <p>A section batches many UPDATEs into one implicit transaction, so if concurrent workers updated
 * random rows across the whole table they would grab overlapping row locks in different orders and
 * deadlock -- a benchmark artifact, not a driver behavior. Each worker therefore updates only its
 * own disjoint id partition ({@link ThreadState#workerId}), so workers never contend; the SELECTs
 * and write-table INSERTs take no conflicting locks, so they stay full-range.
 */
public final class PipelineMixedWorkload implements Workload {

    private PgApi.PipelineHandle pipeline;
    private String insertSql;
    private String selectSql;
    private String updateSql;
    private Object[] chunk;
    private int[] kinds;
    private int batchSize;
    private int executeEvery;
    private int textLength;
    private int rows;
    private int threads;
    private int updateSpan;

    @Override
    public String name() {
        return "pipeline-mixed";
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
    public boolean isSupportedBy(Connection c) {
        return PgApi.supportsPipeline(c);
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.batchSize = Math.max(ctx.batchSize, 1);
        this.executeEvery = Math.max(ctx.batchExecuteEvery, 1);
        this.textLength = ctx.textLength;
        this.rows = Math.max(ctx.rows, 1);
        this.threads = Math.max(ctx.threads, 1);
        // Each worker owns a contiguous id partition for its UPDATEs, so concurrent workers never
        // lock the same row (which would deadlock inside a multi-UPDATE section).
        this.updateSpan = Math.max(rows / threads, 1);
        this.pipeline = PgApi.pipelineHandle(c);
        this.insertSql = "INSERT INTO " + SchemaManager.WRITE_TABLE + " (val1, val2, ts) VALUES ($1, $2, $3)";
        this.selectSql = "SELECT id, val1, val2, val3 FROM " + SchemaManager.READ_TABLE + " WHERE id = $1";
        this.updateSql = "UPDATE " + SchemaManager.READ_TABLE + " SET val1 = $1 WHERE id = $2";
        this.chunk = new Object[batchSize];
        this.kinds = new int[batchSize];
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        OffsetDateTime now = OffsetDateTime.now();
        Object p = pipeline.open();
        try {
            int pending = 0;
            for (int i = 0; i < batchSize; i++) {
                int kind = i % 3;
                Object handle;
                if (kind == 0) {
                    handle = pipeline.queue(
                            p,
                            insertSql,
                            List.of(s.random.nextLong(), WorkloadSupport.text(s.random, textLength), now));
                } else if (kind == 1) {
                    handle = pipeline.queue(p, selectSql, List.of(s.random.nextInt(rows)));
                } else {
                    // Update within this worker's own id partition so concurrent sections never
                    // lock the same row (avoids a benchmark-only deadlock, not a driver limitation).
                    int id = (s.workerId % threads) * updateSpan + s.random.nextInt(updateSpan);
                    handle = pipeline.queue(p, updateSql, List.of(s.random.nextLong(), id));
                }
                chunk[pending] = handle;
                kinds[pending] = kind;
                pending++;
                if (pending >= executeEvery) {
                    flushChunk(p, pending);
                    pending = 0;
                }
            }
            if (pending > 0) {
                flushChunk(p, pending);
            }
        } finally {
            pipeline.close(p);
        }
        return batchSize;
    }

    /** Ends the chunk's section (one round trip) and reads each entry per its kind. */
    private void flushChunk(Object p, int pending) throws SQLException {
        pipeline.sync(p);
        for (int j = 0; j < pending; j++) {
            if (kinds[j] == 1) {
                pipeline.readRows(chunk[j]); // SELECT: stream its rows
            } else {
                pipeline.readCount(chunk[j]); // INSERT / UPDATE: read its update count
            }
            chunk[j] = null;
        }
    }
}
