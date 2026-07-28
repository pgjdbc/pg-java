package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;

/**
 * The driver decides which TLS versions it will negotiate rather than inheriting the JVM's current
 * default. A stock JDK already disables TLS 1.0 and 1.1, but {@code jdk.tls.disabledAlgorithms} is
 * a process-wide setting an operator may have relaxed for some other legacy client; the floor here
 * is the driver's own (RFC 8996).
 */
class TlsProtocolFloorTest {

    private static List<String> protocols(String min, String max) throws Exception {
        SSLContext context = SSLContext.getDefault();
        return List.of(SslMaterials.protocols(context, min, max));
    }

    @Test
    void theDefaultFloorIsTls12() throws Exception {
        List<String> enabled = protocols(null, null);
        assertFalse(enabled.contains("TLSv1"), enabled.toString());
        assertFalse(enabled.contains("TLSv1.1"), enabled.toString());
        assertFalse(enabled.contains("SSLv3"), enabled.toString());
        assertTrue(enabled.contains("TLSv1.2"), enabled.toString());
    }

    @Test
    void anExplicitLowerFloorIsStillHonored() throws Exception {
        // Naming an old version is a deliberate act, and legacy servers exist; the floor is a
        // default, not a prohibition.
        List<String> enabled = protocols("TLSv1", null);
        assertTrue(enabled.contains("TLSv1.2"), enabled.toString());
    }

    @Test
    void anExplicitCeilingStillApplies() throws Exception {
        List<String> enabled = protocols(null, "TLSv1.2");
        assertTrue(enabled.contains("TLSv1.2"), enabled.toString());
        assertFalse(enabled.contains("TLSv1.3"), enabled.toString());
    }

    @Test
    void anInvertedRangeIsRejected() throws Exception {
        SSLContext context = SSLContext.getDefault();
        assertThrows(PgConfigurationException.class, () -> SslMaterials.protocols(context, "TLSv1.3", "TLSv1.2"));
        assertThrows(PgConfigurationException.class, () -> SslMaterials.protocols(context, "TLSv9", null));
    }
}
