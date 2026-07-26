package org.postgresql.client.bench.metrics;

import java.lang.management.ManagementFactory;

/**
 * Per-thread heap-allocation accounting, used to report bytes allocated per
 * operation -- a metric that often separates driver versions more sharply than
 * latency does, since ResultSet materialization and value decode dominate a
 * driver's garbage. Backed by the HotSpot {@code com.sun.management.ThreadMXBean}
 * extension; if that is unavailable (a non-HotSpot JVM), allocation is reported
 * as unsupported rather than failing the run.
 */
public final class Allocation {

    /** Sentinel returned when thread-allocation accounting is unavailable. */
    public static final long UNSUPPORTED = -1L;

    private static final com.sun.management.ThreadMXBean BEAN = resolve();

    private Allocation() {}

    private static com.sun.management.ThreadMXBean resolve() {
        try {
            if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean
                    && bean.isThreadAllocatedMemorySupported()) {
                bean.setThreadAllocatedMemoryEnabled(true);
                return bean;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Non-HotSpot JVM or the extension is absent; fall through.
        }
        return null;
    }

    /** Whether per-thread allocation accounting is available on this JVM. */
    public static boolean supported() {
        return BEAN != null;
    }

    /**
     * Bytes this thread has allocated so far, or {@link #UNSUPPORTED}. Take the
     * difference of two readings on the same thread to measure a region.
     */
    public static long currentThreadBytes() {
        if (BEAN == null) {
            return UNSUPPORTED;
        }
        return BEAN.getThreadAllocatedBytes(Thread.currentThread().threadId());
    }
}
