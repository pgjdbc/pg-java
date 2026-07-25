package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgTlsException;
import org.postgresql.client.core.SslMode;

/**
 * Negative-TLS matrix: {@code sslmode=require} must fail closed when the server does not offer
 * TLS (ADR-0009). The stock {@link AbstractPostgresIT} container serves plaintext, so a client
 * demanding encryption must refuse to fall back rather than silently connect in the clear.
 *
 * <p>This complements {@code TlsIT} (which proves trust/hostname/downgrade failures against a
 * TLS-enabled server): here the server declines the {@code SSLRequest} outright, exercising the
 * {@code requiresEncryption()} branch of the negotiator rather than a certificate-validation path.
 */
@Timeout(120)
@DisabledIfSystemProperty(
        named = AbstractPostgresIT.HOST_PROPERTY,
        matches = ".*",
        disabledReason = "assumes a plaintext-only server; an external pg.it.host server may offer TLS")
class RequireTlsOverPlaintextIT extends AbstractPostgresIT {

    @Test
    void requireFailsClosedWhenServerDeclinesTls() {
        // The stock container has no TLS; require must not fall back to plaintext.
        PgConnectionConfig config = connectionConfig().sslMode(SslMode.REQUIRE).build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }
}
