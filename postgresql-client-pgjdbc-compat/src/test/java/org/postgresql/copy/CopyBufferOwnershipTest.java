package org.postgresql.copy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.PgCopyInStream;

/** Copy buffers handed to caller code are not reused behind its back. */
class CopyBufferOwnershipTest {

    private static Object defaultFor(Class<?> type) {
        return type == long.class ? 0L : type == int.class ? 0 : type == boolean.class ? false : null;
    }

    private static PgConnection core() {
        PgCopyInStream in = (PgCopyInStream) Proxy.newProxyInstance(
                CopyBufferOwnershipTest.class.getClassLoader(),
                new Class<?>[] {PgCopyInStream.class},
                (p, m, a) -> defaultFor(m.getReturnType()));
        return (PgConnection) Proxy.newProxyInstance(
                CopyBufferOwnershipTest.class.getClassLoader(),
                new Class<?>[] {PgConnection.class},
                (p, m, a) -> m.getName().equals("copyIn") ? in : defaultFor(m.getReturnType()));
    }

    @Test
    void copyInBufferIsNotSharedAcrossCalls() throws Exception {
        List<byte[]> seen = new ArrayList<>();
        CopyManager manager = new CopyManager(core());
        manager.copyIn("COPY t FROM STDIN", retaining(new byte[] {1, 2, 3}, seen), 8);
        manager.copyIn("COPY t FROM STDIN", retaining(new byte[] {9, 9, 9}, seen), 8);

        assertNotSame(seen.get(0), seen.get(1));
        assertArrayEquals(new byte[] {1, 2, 3}, Arrays.copyOf(seen.get(0), 3), "the first copy's buffer was reused");
    }

    /** An InputStream that keeps a reference to every buffer it is asked to fill. */
    private static InputStream retaining(byte[] data, List<byte[]> seen) {
        return new ByteArrayInputStream(data) {
            @Override
            public int read(byte[] b, int off, int len) {
                if (seen.isEmpty() || seen.get(seen.size() - 1) != b) {
                    seen.add(b);
                }
                return super.read(b, off, len);
            }
        };
    }
}
