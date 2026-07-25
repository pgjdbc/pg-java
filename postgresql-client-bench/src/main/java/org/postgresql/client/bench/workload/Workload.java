package org.postgresql.client.bench.workload;

import java.sql.Connection;
import java.sql.SQLException;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;

/**
 * A single benchmark scenario. Implementations isolate one driver code path
 * (protocol round-trips, result-set decode, parameter binding, batching, ...).
 *
 * <p>Lifecycle per worker thread: {@link #setup} is called once on the worker's
 * connection before the timed loop; {@link #runOnce} is the single timed unit
 * invoked repeatedly; {@link #teardown} runs once at the end.
 *
 * <p>Anything reusable (prepared statements, buffers) should be created in
 * {@link #setup} and stored on the implementation instance, which is per-worker.
 */
public interface Workload {

    /** Stable identifier used on the CLI and in reports. */
    String name();

    /** One-time per-connection preparation (e.g. prepare statements). */
    default void setup(Connection c, BenchmarkContext ctx) throws SQLException {}

    /**
     * Execute one timed unit of work.
     *
     * @return the number of logical operations this unit represents (usually 1,
     *         but e.g. a batch insert may report its batch size).
     */
    int runOnce(Connection c, ThreadState s) throws SQLException;

    /** One-time per-connection cleanup. Must not throw. */
    default void teardown(Connection c) {}

    /**
     * Whether this workload can run against the driver behind the given connection.
     * Workloads that reach for driver-specific APIs with no JDBC equivalent (COPY)
     * override this to detect the API, so the runner can skip the workload on a
     * driver that lacks it rather than report a failed, zero-op cell. Probed once,
     * before the run, on a throwaway connection.
     */
    default boolean isSupportedBy(Connection c) {
        return true;
    }

    /**
     * Whether this workload manages its own connections inside {@link #runOnce}
     * (e.g. the connect benchmark opens/closes per iteration). When true the
     * runner passes {@code null} for the connection and does not pre-open one.
     */
    default boolean managesOwnConnection() {
        return false;
    }

    /**
     * Whether this workload writes to the shared write table ({@code bench_ingest}).
     * When true the runner truncates that table before the workload starts so its
     * results do not depend on how many rows earlier workloads left behind.
     */
    default boolean usesWriteTable() {
        return false;
    }

    /**
     * Whether this workload mutates rows in the shared read table ({@code bench_data}),
     * leaving dead tuples behind. When true the runner runs {@code VACUUM (ANALYZE)}
     * on that table before the <em>next</em> workload starts, so bloat from this run
     * does not skew a later reader.
     */
    default boolean dirtiesReadTable() {
        return false;
    }
}
