package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * The central architectural differentiator (ADR-0001, C24.2): the driver never holds a
 * {@code synchronized} monitor across a blocking I/O call, so a virtual thread doing driver I/O does
 * not pin its carrier. This load test drives many virtual threads through real blocking queries and
 * asserts, via the JFR {@code jdk.VirtualThreadPinned} event, that no pin occurs inside the driver's
 * transport layer.
 *
 * <p>Runs over the plaintext {@link AbstractPostgresIT} harness ({@code sslMode=DISABLE}) so it
 * exercises {@code SocketTransport} in isolation. A TLS variant is deliberately excluded: the JDK
 * {@code SSLSocket} internals use {@code synchronized} and can pin a carrier on Java 21 for reasons
 * outside the driver, which would make the assertion flaky.
 *
 * <p>The {@code jdk.VirtualThreadPinned} threshold is set to zero so even sub-millisecond pins are
 * recorded (the default only captures pins longer than 20ms). Pins are filtered to those whose stack
 * trace enters driver code ({@code org.postgresql}, minus this test's own package), isolating the
 * driver from incidental JDK/classloader pins and keeping the assertion stable. The filter was
 * originally scoped to {@code ...core.transport} alone, which could not see a pin anywhere else in
 * the driver -- and did not see a real one in the compat layer's catalog lookups.
 *
 * <p>Two limits are worth stating rather than assuming away. This test only proves the workload it
 * drives, and since JEP 491 (Java 24) {@code synchronized} no longer pins at all, so on a modern JDK
 * it cannot fail for the reason it was written. {@code NoSynchronizedSourcePolicyTest} carries the
 * rule statically on every JDK; this IT is the dynamic backstop for the pin sources a source scan
 * cannot see (native frames, JDK internals reached from driver code).
 */
@Timeout(120)
class VirtualThreadPinningIT extends AbstractPostgresIT {

    /** Driver code: any pin whose stack enters this root counts... */
    private static final String DRIVER_ROOT = "org.postgresql";

    /** ...except frames from the integration harness itself, which is test code, not the driver. */
    private static final String TEST_PACKAGE = "org.postgresql.client.core.it";

    /** More tasks than any plausible carrier pool (CPU count), yet under the server's default
     * {@code max_connections=100} since each task holds its own connection for its lifetime. */
    private static final int TASKS = 50;

    private static final int ROUNDS = 3;
    private static final int SERIES = 5000;

    @Test
    void driverIoDoesNotPinCarriersUnderVirtualThreadLoad() throws Exception {
        Recording recording = new Recording();
        recording.enable("jdk.VirtualThreadPinned").withThreshold(Duration.ZERO);
        recording.start();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < TASKS; i++) {
                futures.add(executor.submit(VirtualThreadPinningIT::runQueries));
            }
            for (Future<?> future : futures) {
                future.get(); // propagate any per-task assertion or connection failure
            }
        }

        recording.stop();
        Path dump = Files.createTempFile("vthread-pinning", ".jfr");
        try {
            recording.dump(dump);
            List<RecordedEvent> driverPins = new ArrayList<>();
            for (RecordedEvent event : RecordingFile.readAllEvents(dump)) {
                if (pinnedInDriverTransport(event)) {
                    driverPins.add(event);
                }
            }
            assertTrue(
                    driverPins.isEmpty(),
                    () -> "the driver transport pinned a carrier thread " + driverPins.size() + " time(s):\n"
                            + describe(driverPins));
        } finally {
            Files.deleteIfExists(dump);
            recording.close();
        }
    }

    /** Opens a fresh connection and fully drains several server-side series, forcing blocking reads. */
    private static void runQueries() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            for (int round = 0; round < ROUNDS; round++) {
                int rows = 0;
                try (PgResultStream rs = connection.execute("SELECT * FROM generate_series(1, " + SERIES + ")")) {
                    while (rs.next()) {
                        rs.currentRow().getInt(1);
                        rows++;
                    }
                }
                assertEquals(SERIES, rows, "expected the full series on every round");
            }
        }
    }

    private static boolean pinnedInDriverTransport(RecordedEvent event) {
        RecordedStackTrace stack = event.getStackTrace();
        if (stack == null) {
            return false;
        }
        return stack.getFrames().stream()
                .filter(frame -> frame.getMethod() != null && frame.getMethod().getType() != null)
                .map(frame -> frame.getMethod().getType().getName())
                .anyMatch(type -> type.startsWith(DRIVER_ROOT) && !type.startsWith(TEST_PACKAGE));
    }

    private static String describe(List<RecordedEvent> pins) {
        return pins.stream().map(VirtualThreadPinningIT::describeEvent).collect(Collectors.joining("\n  --\n"));
    }

    private static String describeEvent(RecordedEvent event) {
        return event.getStackTrace().getFrames().stream()
                .limit(8)
                .map(frame -> "    at " + frame.getMethod().getType().getName() + "."
                        + frame.getMethod().getName())
                .collect(Collectors.joining("\n"));
    }
}
