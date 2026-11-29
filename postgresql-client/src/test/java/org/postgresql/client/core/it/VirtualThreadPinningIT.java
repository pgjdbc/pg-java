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
import jdk.jfr.ValueDescriptor;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedObject;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.PgConnection;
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

    private static final String PINNED_EVENT = "jdk.VirtualThreadPinned";

    private static final int ROUNDS = 3;
    private static final int SERIES = 5000;

    @Test
    void driverIoDoesNotPinCarriersUnderVirtualThreadLoad() throws Exception {
        // The JDK sets up sun.nio.ch.Poller lazily, the first time a virtual thread parks on socket
        // I/O. If many virtual threads reach that point at once, all but one wait on the class
        // initializer and pin their carriers ("Waited for initialization of sun.nio.ch.Poller by
        // another thread"). That is a JDK limitation (JDK-8369238), not a driver pin, so one virtual
        // thread runs the same blocking-read workload first to initialize the poller before
        // recording starts.
        try (ExecutorService warmup = Executors.newVirtualThreadPerTaskExecutor()) {
            warmup.submit(VirtualThreadPinningIT::runQueries).get();
        }

        Recording recording = new Recording();
        recording.enable(PINNED_EVENT).withThreshold(Duration.ZERO);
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
        // Dumped under the module's target/ (failsafe's working directory) rather than the system
        // temp dir, so a failing run leaves the recording where CI uploads it as an artifact.
        Path dumpDir = Files.createDirectories(Path.of("target", "jfr"));
        Path dump = Files.createTempFile(dumpDir, "virtual-thread-pinning-", ".jfr");
        boolean passed = false;
        try {
            recording.dump(dump);
            List<RecordedEvent> allPins = new ArrayList<>();
            List<RecordedEvent> driverPins = new ArrayList<>();
            for (RecordedEvent event : RecordingFile.readAllEvents(dump)) {
                if (PINNED_EVENT.equals(event.getEventType().getName())) {
                    allPins.add(event);
                }
                if (pinnedInDriverTransport(event)) {
                    driverPins.add(event);
                }
            }
            assertTrue(
                    driverPins.isEmpty(),
                    () -> "the driver transport pinned a carrier thread " + driverPins.size() + " time(s)"
                            + " (" + allPins.size() + " " + PINNED_EVENT + " event(s) recorded in total)\n"
                            + describeJvm() + "\n"
                            + "  recording kept at: " + dump.toAbsolutePath() + "\n"
                            + describe(driverPins));
            passed = true;
        } finally {
            if (passed) {
                Files.deleteIfExists(dump);
            } else {
                System.err.println("VirtualThreadPinningIT: JFR recording kept at " + dump.toAbsolutePath());
            }
            recording.close();
        }
    }

    /** Opens a fresh connection and fully drains several server-side series, forcing blocking reads. */
    private static void runQueries() {
        try (PgConnection connection = PgConnections.connect(connectionConfig().build())) {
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

    private static String describeJvm() {
        return "  jvm: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version")
                + " (" + System.getProperty("java.vm.vendor") + ", vm " + System.getProperty("java.vm.version")
                + ", " + System.getProperty("os.name") + " " + System.getProperty("os.arch") + ")";
    }

    /**
     * Reports every field the running JDK recorded for the event, not a fixed list: the field set of
     * {@code jdk.VirtualThreadPinned} varies by release (newer JDKs record more, such as the pinning
     * reason, blocking operation and carrier thread), so a fixed list would either miss data on a newer
     * JDK or fail on an older one. The fields this test most wants are also named when absent, so a
     * report from an older JDK says so rather than silently omitting them.
     */
    private static String describeEvent(RecordedEvent event) {
        StringBuilder out = new StringBuilder();
        out.append("  event: ").append(event.getEventType().getName());
        if (event.getEventType().getLabel() != null) {
            out.append(" (").append(event.getEventType().getLabel()).append(')');
        }
        out.append('\n');
        for (ValueDescriptor field : event.getFields()) {
            if (field.getName().equals("stackTrace")) {
                continue;
            }
            out.append("    ").append(field.getName());
            if (field.getLabel() != null) {
                out.append(" [").append(field.getLabel()).append(']');
            }
            out.append(": ")
                    .append(describeValue(event.getValue(field.getName())))
                    .append('\n');
        }
        for (String expected : new String[] {"pinnedReason", "blockingOperation", "carrierThread"}) {
            if (!event.hasField(expected)) {
                out.append("    ").append(expected).append(": <not a field of this JDK's event>\n");
            }
        }
        RecordedStackTrace stack = event.getStackTrace();
        if (stack == null) {
            out.append("    stackTrace: <none>");
            return out.toString();
        }
        out.append("    stackTrace (")
                .append(stack.getFrames().size())
                .append(" frame(s)")
                .append(stack.isTruncated() ? ", TRUNCATED by the JFR stack depth limit" : "")
                .append("):\n");
        out.append(stack.getFrames().stream()
                .map(VirtualThreadPinningIT::describeFrame)
                .collect(Collectors.joining("\n")));
        return out.toString();
    }

    private static String describeValue(@Nullable Object value) {
        if (value instanceof RecordedThread thread) {
            return "javaName=" + thread.getJavaName()
                    + ", javaThreadId=" + thread.getJavaThreadId()
                    + ", virtual=" + thread.isVirtual()
                    + ", osName=" + thread.getOSName()
                    + ", osThreadId=" + thread.getOSThreadId();
        }
        if (value instanceof RecordedClass type) {
            return type.getName();
        }
        if (value instanceof RecordedObject object) {
            return object.toString().replace("\n", " ").replaceAll("\\s+", " ").trim();
        }
        return String.valueOf(value);
    }

    private static String describeFrame(RecordedFrame frame) {
        RecordedMethod method = frame.getMethod();
        String where;
        if (method == null) {
            where = "<unknown method>";
        } else {
            String type = method.getType() == null
                    ? "<unknown type>"
                    : method.getType().getName();
            where = type + "." + method.getName() + method.getDescriptor();
        }
        return "      at " + where + " (line " + frame.getLineNumber() + ", bci " + frame.getBytecodeIndex() + ", "
                + frame.getType() + ")";
    }
}
