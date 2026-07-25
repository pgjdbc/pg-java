/**
 * Per-call CPU micro-benchmarks (N5.1) for the driver's server-free hot paths.
 *
 * <p>These measure the internal per-operation CPU of postgresql-client and postgresql-client-protocol -- value
 * codecs, the sans-I/O frame reader/writer, the write buffer -- with no database in the loop, so
 * the ~3-5% macro noise of the {@code postgresql-client-bench} pgbench-style harness cannot drown the signal.
 * Run with {@code java -jar target/postgresql-client-bench-jmh.jar <regex>}; see the module README.
 */
package org.postgresql.client.bench.jmh;
