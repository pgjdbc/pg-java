package org.postgresql.client.bench.cli;

import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.RunResult;
import org.postgresql.client.bench.core.Runner;
import org.postgresql.client.bench.db.ConnectionFactory;
import org.postgresql.client.bench.db.DataLoader;
import org.postgresql.client.bench.db.ManagedPostgres;
import org.postgresql.client.bench.db.SchemaManager;
import org.postgresql.client.bench.output.CsvReporter;
import org.postgresql.client.bench.output.JsonReporter;
import org.postgresql.client.bench.output.Reporter;
import org.postgresql.client.bench.output.TableReporter;
import org.postgresql.client.bench.workload.WorkloadRegistry;
import org.postgresql.client.bench.workload.impl.ScriptWorkload;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * The postgresql-client-bench command line. Validates arguments, builds the run context,
 * executes the selected workloads, and reports results. The JDBC driver under
 * test (pg-java or pgjdbc) is supplied externally, never bundled.
 */
@Command(
        name = "postgresql-client-bench",
        mixinStandardHelpOptions = true,
        version = "postgresql-client-bench 0.1.0",
        sortOptions = false,
        description = "Benchmark a JDBC driver (not the database) against PostgreSQL.")
public final class BenchCommand implements Callable<Integer> {

    // --- Connection -------------------------------------------------------
    @Option(names = "--url", description = "JDBC URL. Exactly one of --url or --pg is required.")
    String url;

    @Option(
            names = "--pg",
            description = "Run a disposable, benchmark-tuned PostgreSQL in Docker and bench against "
                    + "it (mutually exclusive with --url). Bare version (16, 17.2) -> image "
                    + "postgres:<v>; a value containing ':' or '/' is a full image reference.")
    String pg;

    @Option(
            names = "--pg-conf",
            description = "Extra PostgreSQL server setting key=value passed as -c key=value "
                    + "(repeatable; only valid with --pg; user values override the defaults).")
    List<String> pgConf = new ArrayList<>();

    @Option(names = "--user", description = "Database user.")
    String user;

    @Option(names = "--password", description = "Database password.")
    String password;

    @Option(names = "--driver-class", description = "Explicit JDBC Driver class name.")
    String driverClass;

    @Option(
            names = "--driver-jar",
            description = "Path(s) to external driver jar(s), loaded dynamically (needed with java -jar). "
                    + "Separate multiple jars with the platform path separator (: or ;) or a comma.")
    String driverJar;

    @Option(names = "--prop", description = "Passthrough connection property key=value (repeatable).")
    Map<String, String> props = new LinkedHashMap<>();

    @Option(
            names = "--label",
            description = "Free-form run label recorded in the report (e.g. pg-java-native, pg-java-compat, "
                    + "pgjdbc-42.7.4). Distinguishes runs whose driver names collide.")
    String label;

    // --- Selection --------------------------------------------------------
    @Option(
            names = "--workload",
            description = "Comma-separated workloads, or 'all'. Default: all built-ins, "
                    + "or just the --script workloads when any are given.")
    String workload;

    @Option(
            names = "--script",
            description = "Path to a custom SQL script run as a workload, named by file (repeatable). "
                    + "Placeholders :id :int :long :double :text become bound parameters.")
    List<String> scripts = new ArrayList<>();

    // --- Load shape -------------------------------------------------------
    @Option(names = "--threads", description = "Worker threads (default: 1).")
    int threads = 1;

    @Option(names = "--connections", description = "Connection count (default: = --threads).")
    Integer connections;

    @Option(
            names = "--virtual-threads",
            description = "Run workers on virtual threads instead of platform threads. Pair with a high "
                    + "--threads count to exercise the high-concurrency, non-pinning scenario.")
    boolean virtualThreads;

    @Option(names = "--duration", description = "Measured run length, e.g. 30s, 2m (default: 10s).")
    String duration = "10s";

    @Option(names = "--count", description = "Total iterations to run instead of a duration.")
    Long count;

    @Option(names = "--warmup", description = "Warmup length, e.g. 5s (default: 2s).")
    String warmup = "2s";

    @Option(
            names = "--repeat",
            description =
                    "Measured phases per workload; report the median (default: 1). " + "Use 5 for publishable numbers.")
    int repeat = 1;

    @Option(
            names = "--rate",
            description = "Target ops/sec across all workers (open-loop, coordinated-omission honest); "
                    + "0 = unlimited closed-loop (default: 0).")
    double rate = 0.0;

    // --- Data knobs -------------------------------------------------------
    @Option(names = "--rows", description = "Rows per query / dataset size (default: 1000).")
    int rows = 1000;

    @Option(names = "--batch-size", description = "Rows added to the batch per timed iteration (default: 100).")
    int batchSize = 100;

    @Option(
            names = "--batch-execute-every",
            description = "Call executeBatch() after this many rows are added (default: 100).")
    int batchExecuteEvery = 100;

    @Option(names = "--fetch-size", description = "JDBC fetch size; 0 = driver default.")
    int fetchSize = 0;

    @Option(names = "--prepare-threshold", description = "pgjdbc prepareThreshold (default: 5).")
    int prepareThreshold = 5;

    @Option(names = "--seed", description = "RNG seed for deterministic data (default: 1).")
    long seed = 1L;

    @Option(
            names = "--read-ratio",
            description = "Fraction of ops that are reads in the mixed workload, 0.0-1.0 (default: 0.8).")
    double readRatio = 0.8;

    @Option(
            names = "--statements-per-tx",
            description = "Statements per transaction in fat-tx; 1 = skinny (default: 10).")
    int statementsPerTx = 10;

    @Option(names = "--query-timeout", description = "Statement query timeout in seconds; 0 = none (default: 0).")
    int queryTimeout = 0;

    @Option(names = "--text-length", description = "Length of generated text values for write workloads (default: 16).")
    int textLength = 16;

    // --- Schema -----------------------------------------------------------
    @Option(names = "--setup", description = "Create the benchmark schema and load --rows rows before running.")
    boolean setup;

    @Option(names = "--cleanup", description = "Drop the benchmark schema after running.")
    boolean cleanup;

    // --- Output -----------------------------------------------------------
    @Option(names = "--output", description = "Output format: table (default), json, csv.")
    String output = "table";

    @Option(names = "--output-file", description = "Write results to this file instead of stdout.")
    String outputFile;

    @Override
    public Integer call() throws Exception {
        validate();

        WorkloadRegistry registry = new WorkloadRegistry();
        List<String> scriptNames = registerScripts(registry);

        // Default selection: all built-ins, or just the scripts when any were
        // given (and the user did not name workloads explicitly).
        String selection = workload;
        if (selection == null) {
            selection = scriptNames.isEmpty() ? "all" : String.join(",", scriptNames);
        }
        List<String> selected = registry.resolve(selection);

        Properties properties = new Properties();
        if (user != null) {
            properties.setProperty("user", user);
        }
        if (password != null) {
            properties.setProperty("password", password);
        }
        for (Map.Entry<String, String> e : props.entrySet()) {
            properties.setProperty(e.getKey(), e.getValue());
        }

        // Managed-server mode: start a disposable, benchmark-tuned PostgreSQL and
        // point the run at it. A fresh container has no schema, so setup is implied
        // and cleanup is pointless (the container is discarded).
        ManagedPostgres managed = null;
        String jdbcUrl = url;
        boolean doSetup = setup;
        boolean doCleanup = cleanup;
        String serverMode = "external";
        if (pg != null && !pg.isBlank()) {
            String pgUser = user != null ? user : "bench";
            String pgPassword = password != null ? password : "bench";
            managed = new ManagedPostgres(pg, pgUser, pgPassword, pgConf);
            System.err.println("pg: starting managed PostgreSQL (" + managed.image() + ")");
            managed.start();
            jdbcUrl = managed.jdbcUrl();
            serverMode = "managed";
            // The client must authenticate as the container's role even when the
            // user did not pass --user/--password.
            properties.setProperty("user", pgUser);
            properties.setProperty("password", pgPassword);
            if (!doSetup) {
                System.err.println("setup: implied by --pg");
                doSetup = true;
            }
            if (doCleanup) {
                System.err.println("cleanup: skipped (--pg container is discarded)");
                doCleanup = false;
            }
        }

        try {

            ConnectionFactory factory = ConnectionFactory.create(jdbcUrl, properties, driverJar, driverClass);

            int conns = connections != null ? connections : threads;
            BenchmarkContext.Builder ctxBuilder = BenchmarkContext.builder()
                    .connectionFactory(factory)
                    .threads(threads)
                    .connections(conns)
                    .virtualThreads(virtualThreads)
                    .warmupNanos(Durations.parseNanos(warmup))
                    .rows(rows)
                    .batchSize(batchSize)
                    .batchExecuteEvery(batchExecuteEvery)
                    .fetchSize(fetchSize)
                    .prepareThreshold(prepareThreshold)
                    .seed(seed)
                    .readRatio(readRatio)
                    .statementsPerTx(statementsPerTx)
                    .queryTimeoutSeconds(queryTimeout)
                    .textLength(textLength)
                    .ratePerSec(rate)
                    .repeat(repeat);

            if (count != null) {
                ctxBuilder.count(count);
            } else {
                ctxBuilder.durationNanos(Durations.parseNanos(duration));
            }
            BenchmarkContext ctx = ctxBuilder.build();

            // Verify connectivity and measure a baseline round-trip before we start.
            long rttMicros = probeRoundTrip(factory);
            Map<String, String> dbMeta = probeMetadata(factory);

            if (doSetup) {
                System.err.println("setup: creating schema and loading " + rows + " rows");
                SchemaManager schema = new SchemaManager(factory);
                schema.create();
                new DataLoader(factory).load(rows, seed);
            }

            // Probe driver capabilities once, up front, and drop workloads the driver
            // cannot run (e.g. COPY on a driver that is not an org.postgresql.PGConnection,
            // like pg-java's native driver) so they are skipped cleanly instead of reported
            // as failed, zero-op cells.
            List<String> runnable = new ArrayList<>();
            try (Connection probeConn = factory.open()) {
                for (String name : selected) {
                    if (registry.factory(name).get().isSupportedBy(probeConn)) {
                        runnable.add(name);
                    } else {
                        System.err.println("skipping workload: " + name + " (driver lacks the required API)");
                    }
                }
            }

            // Reset shared-table state between workloads so results are independent of
            // the order workloads run in: vacuum the read table after a workload that
            // left dead tuples behind, and -- for writers -- truncate the write table
            // before every measured phase (see the per-phase hook below).
            SchemaManager schemaReset = new SchemaManager(factory);
            Runner runner = new Runner(ctx);
            List<RunResult> results = new ArrayList<>();
            boolean prevDirtiedReadTable = false;
            for (String name : runnable) {
                var workloadFactory = registry.factory(name);
                org.postgresql.client.bench.workload.Workload probe = workloadFactory.get();
                if (prevDirtiedReadTable) {
                    schemaReset.vacuumReadTable();
                }
                prevDirtiedReadTable = probe.dirtiesReadTable();

                // Truncate the write table before warmup and before EVERY measured repeat
                // (not just once per workload), so repeated/long writer runs measure
                // steady-state insert throughput rather than a decay curve as bench_ingest
                // bloats across back-to-back phases. Read-only workloads get a no-op.
                Runnable beforePhase = probe.usesWriteTable()
                        ? () -> {
                            try {
                                schemaReset.resetWriteTable();
                            } catch (SQLException e) {
                                throw new RuntimeException("failed to reset the write table between phases", e);
                            }
                        }
                        : () -> {};

                System.err.println("running workload: " + name);
                results.addAll(runner.run(name, workloadFactory, beforePhase));
            }

            Map<String, String> env = new LinkedHashMap<>();
            env.put("jvm", System.getProperty("java.version"));
            if (label != null && !label.isBlank()) {
                env.put("label", label);
            }
            env.put("url", sanitize(jdbcUrl));
            env.put("server", serverMode);
            if (managed != null) {
                env.put("pg-image", managed.image());
                env.put("pg-server-args", managed.appliedServerArgs());
            }
            env.putAll(dbMeta);
            env.put("threads", String.valueOf(threads));
            env.put("connections", String.valueOf(conns));
            env.put("worker-threads", virtualThreads ? "virtual" : "platform");
            env.put("mode", count != null ? ("count=" + count) : ("duration=" + duration));
            env.put("rate", rate > 0 ? (rate + " ops/sec (open-loop)") : "unlimited (closed-loop)");
            env.put("warmup", warmup);
            env.put("baseline-rtt", rttMicros + " us");

            PrintStream target = System.out;
            boolean closeTarget = false;
            if (outputFile != null && !outputFile.isBlank()) {
                target = new PrintStream(new FileOutputStream(outputFile), true, StandardCharsets.UTF_8);
                closeTarget = true;
            }
            try {
                Reporter reporter = newReporter(output, target);
                reporter.report(env, results);
            } finally {
                if (closeTarget) {
                    target.close();
                }
            }

            if (doCleanup) {
                System.err.println("cleanup: dropping schema");
                new SchemaManager(factory).drop();
            }

            // Exit non-zero when any workload was effectively broken, so scripted
            // matrices notice a bad cell instead of treating a 0-op run as a success.
            return exitCode(results);

        } finally {
            if (managed != null) {
                System.err.println("pg: stopping managed PostgreSQL");
                managed.close();
            }
        }
    }

    /**
     * Return 1 if any workload produced no operations at all, or failed more than
     * half of its attempts (ops + errors); otherwise 0. Documented in the README
     * exit-code contract.
     */
    private static int exitCode(List<RunResult> results) {
        for (RunResult r : results) {
            long ops = r.stats.totalOps;
            long errors = r.stats.errors;
            long attempts = ops + errors;
            if (ops == 0 || (attempts > 0 && errors * 2 > attempts)) {
                return 1;
            }
        }
        return 0;
    }

    /** Fail fast on out-of-range options before opening any connection. */
    void validate() {
        boolean hasUrl = url != null && !url.isBlank();
        boolean hasPg = pg != null && !pg.isBlank();
        if (hasUrl == hasPg) {
            throw new IllegalArgumentException(
                    "exactly one of --url or --pg is required (got " + (hasUrl ? "both" : "neither") + ")");
        }
        if (!pgConf.isEmpty() && !hasPg) {
            throw new IllegalArgumentException("--pg-conf is only valid with --pg");
        }
        if (threads < 1) {
            throw new IllegalArgumentException("--threads must be >= 1");
        }
        if (connections != null && connections < 1) {
            throw new IllegalArgumentException("--connections must be >= 1");
        }
        if (connections != null && connections != threads) {
            // Dedicated-connection sharing (threads > connections) is not wired up
            // yet; ctx.connections is currently ignored and equals thread count.
            throw new IllegalArgumentException("--connections is not yet implemented separately from --threads; "
                    + "omit it or set it equal to --threads");
        }
        if (rows < 0) {
            throw new IllegalArgumentException("--rows must be >= 0");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("--batch-size must be >= 1");
        }
        if (batchExecuteEvery < 1) {
            throw new IllegalArgumentException("--batch-execute-every must be >= 1");
        }
        if (fetchSize < 0) {
            throw new IllegalArgumentException("--fetch-size must be >= 0");
        }
        if (readRatio < 0.0 || readRatio > 1.0) {
            throw new IllegalArgumentException("--read-ratio must be between 0.0 and 1.0");
        }
        if (statementsPerTx < 1) {
            throw new IllegalArgumentException("--statements-per-tx must be >= 1");
        }
        if (queryTimeout < 0) {
            throw new IllegalArgumentException("--query-timeout must be >= 0");
        }
        if (textLength < 0) {
            throw new IllegalArgumentException("--text-length must be >= 0");
        }
        if (rate < 0) {
            throw new IllegalArgumentException("--rate must be >= 0");
        }
        if (count != null && count < 1) {
            throw new IllegalArgumentException("--count must be >= 1");
        }
        if (repeat < 1) {
            throw new IllegalArgumentException("--repeat must be >= 1");
        }
        // Surface duration/format errors here rather than mid-run.
        Durations.parseNanos(warmup);
        if (count == null) {
            Durations.parseNanos(duration);
        }
        newReporter(output, System.out);
    }

    /** Read, parse, and register each --script file; returns the workload names. */
    private List<String> registerScripts(WorkloadRegistry registry) throws Exception {
        List<String> names = new ArrayList<>();
        for (String path : scripts) {
            Path p = Path.of(path);
            String content = Files.readString(p);
            String fileName = p.getFileName().toString();
            int dot = fileName.lastIndexOf('.');
            final String name = dot > 0 ? fileName.substring(0, dot) : fileName;
            final List<ScriptWorkload.Stmt> model = ScriptWorkload.parse(content);
            registry.registerNamed(name, () -> new ScriptWorkload(name, model));
            names.add(name);
        }
        return names;
    }

    static Reporter newReporter(String format, PrintStream target) {
        return switch (format == null ? "table" : format.toLowerCase()) {
            case "json" -> new JsonReporter(target);
            case "csv" -> new CsvReporter(target);
            case "table" -> new TableReporter(target);
            default -> throw new IllegalArgumentException("unknown --output format: " + format + " (table, json, csv)");
        };
    }

    private static long probeRoundTrip(ConnectionFactory factory) throws Exception {
        try (Connection c = factory.open()) {
            long start = System.nanoTime();
            c.isValid(5);
            return (System.nanoTime() - start) / 1000L;
        }
    }

    /**
     * Read driver and server identity so results are self-describing. The tool
     * never bundles the driver, so this is the only record of which one ran.
     */
    private static Map<String, String> probeMetadata(ConnectionFactory factory) {
        Map<String, String> m = new LinkedHashMap<>();
        try (Connection c = factory.open()) {
            DatabaseMetaData md = c.getMetaData();
            m.put("driver", md.getDriverName());
            m.put("driver-version", md.getDriverVersion());
            m.put("db", md.getDatabaseProductName());
            m.put("db-version", md.getDatabaseProductVersion());
        } catch (Exception e) {
            m.put("driver-version", "unknown");
            m.put("db-version", "unknown");
        }
        return m;
    }

    /** Strip any user/password embedded in the URL before printing it. */
    private static String sanitize(String url) {
        return url.replaceAll("(?i)(password=)[^&;]*", "$1***");
    }

    public static int run(String[] args) {
        return new CommandLine(new BenchCommand()).execute(args);
    }
}
