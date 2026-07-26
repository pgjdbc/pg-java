package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.LoopbackPgServer;
import org.postgresql.client.protocol.MessageType;

/**
 * Multi-host selection (Phase 20, N1.18): {@code targetServerType} filtering, the preferred-type
 * two-pass fallback, failover past a dead host, and {@code loadBalanceHosts} -- over loopback
 * fake servers whose {@code SHOW transaction_read_only} answer marks each as primary (off) or
 * standby (on). No Docker.
 */
@Timeout(30)
class TargetServerTypeSelectionTest {

    private static void writeAll(OutputStream out, byte[]... messages) throws IOException {
        for (byte[] message : messages) {
            out.write(message);
        }
    }

    /** A scripted server whose {@code SHOW transaction_read_only} always answers {@code readOnly}. */
    private static LoopbackPgServer pgServer(String readOnly) throws IOException {
        LoopbackPgServer server = LoopbackPgServer.start();
        server.onStartup((frame, out) -> writeAll(
                out,
                BackendWire.authenticationOk(),
                BackendWire.parameterStatus("server_version_num", "180000"),
                BackendWire.parameterStatus("client_encoding", "UTF8"),
                BackendWire.backendKeyData(1, 2),
                BackendWire.readyForQuery('I')));
        server.onMessage((frame, out) -> {
            if (frame.type() == MessageType.Frontend.QUERY) {
                writeAll(
                        out,
                        BackendWire.rowDescription("transaction_read_only"),
                        BackendWire.dataRow(readOnly),
                        BackendWire.commandComplete("SHOW"),
                        BackendWire.readyForQuery('I'));
            }
            // Terminate ('X') needs no reply.
        });
        return server;
    }

    private static LoopbackPgServer primary() throws IOException {
        return pgServer("off");
    }

    private static LoopbackPgServer standby() throws IOException {
        return pgServer("on");
    }

    private static PgConnectionConfig config(TargetServerType target, LoopbackPgServer... hosts) {
        PgConnectionConfig.Builder builder = PgConnectionConfig.builder()
                .user("app")
                .database("appdb")
                .connectTimeout(Duration.ofSeconds(5))
                .socketTimeout(Duration.ofSeconds(5))
                .sslMode(SslMode.DISABLE)
                .forceSessionDefaults(false)
                .targetServerType(target);
        for (LoopbackPgServer host : hosts) {
            builder.host(host.host(), host.port());
        }
        return builder.build();
    }

    /** What the connected server reports; distinguishes primary from standby fakes. */
    private static boolean isReadOnly(CoreConnection connection) {
        try (PgResultStream rs = connection.execute("show transaction_read_only")) {
            return rs.next() && "on".equalsIgnoreCase(rs.currentRow().getString(1));
        }
    }

    @Test
    void primaryTargetSkipsAStandbyEarlierInTheList() throws IOException {
        try (LoopbackPgServer standby = standby();
                LoopbackPgServer primary = primary()) {
            try (CoreConnection connection =
                    (CoreConnection) PgConnections.connect(config(TargetServerType.PRIMARY, standby, primary))) {
                assertFalse(isReadOnly(connection), "PRIMARY must land on the read-write server");
            }
            assertEquals(1, standby.connections(), "the standby was probed once and rejected");
            assertEquals(1, primary.connections());
        }
    }

    @Test
    void secondaryTargetSkipsAPrimaryEarlierInTheList() throws IOException {
        try (LoopbackPgServer primary = primary();
                LoopbackPgServer standby = standby()) {
            try (CoreConnection connection =
                    (CoreConnection) PgConnections.connect(config(TargetServerType.SECONDARY, primary, standby))) {
                assertTrue(isReadOnly(connection), "SECONDARY must land on the read-only server");
            }
            assertEquals(1, primary.connections(), "the primary was probed once and rejected");
            assertEquals(1, standby.connections());
        }
    }

    @Test
    void preferSecondaryPicksAStandbyOnTheFirstPass() throws IOException {
        try (LoopbackPgServer primary = primary();
                LoopbackPgServer standby = standby()) {
            try (CoreConnection connection = (CoreConnection)
                    PgConnections.connect(config(TargetServerType.PREFER_SECONDARY, primary, standby))) {
                assertTrue(isReadOnly(connection));
            }
            assertEquals(1, primary.connections());
            assertEquals(1, standby.connections());
        }
    }

    @Test
    void preferSecondaryFallsBackToAPrimaryOnTheRelaxedPass() throws IOException {
        try (LoopbackPgServer first = primary();
                LoopbackPgServer second = primary()) {
            try (CoreConnection connection =
                    (CoreConnection) PgConnections.connect(config(TargetServerType.PREFER_SECONDARY, first, second))) {
                assertFalse(isReadOnly(connection), "with no standby anywhere, any server wins on pass two");
            }
            // Pass one probed and rejected both; pass two reconnected to the first host.
            assertEquals(2, first.connections());
            assertEquals(1, second.connections());
        }
    }

    @Test
    void requiredTypeUnavailableFailsClosed() throws IOException {
        try (LoopbackPgServer first = standby();
                LoopbackPgServer second = standby()) {
            PgConnectionException e = assertThrows(
                    PgConnectionException.class,
                    () -> PgConnections.connect(config(TargetServerType.PRIMARY, first, second)));
            assertTrue(e.getMessage().contains("could not connect"), e.getMessage());
            // Both were probed (and rejected); PRIMARY makes a single pass.
            assertEquals(1, first.connections());
            assertEquals(1, second.connections());
        }
    }

    @Test
    void failsOverPastADeadHost() throws IOException {
        LoopbackPgServer dead = LoopbackPgServer.start();
        int deadPort = dead.port();
        String deadHost = dead.host();
        dead.close(); // nothing listens on the port anymore -> connection refused
        try (LoopbackPgServer live = primary()) {
            PgConnectionConfig config = PgConnectionConfig.builder()
                    .user("app")
                    .database("appdb")
                    .connectTimeout(Duration.ofSeconds(5))
                    .socketTimeout(Duration.ofSeconds(5))
                    .sslMode(SslMode.DISABLE)
                    .forceSessionDefaults(false)
                    .host(deadHost, deadPort)
                    .host(live.host(), live.port())
                    .build();
            try (CoreConnection connection = (CoreConnection) PgConnections.connect(config)) {
                assertFalse(isReadOnly(connection));
            }
            assertEquals(1, live.connections());
        }
    }

    @Test
    void loadBalancingReachesEveryHostAcrossConnects() throws IOException {
        try (LoopbackPgServer first = primary();
                LoopbackPgServer second = primary()) {
            PgConnectionConfig config = PgConnectionConfig.builder()
                    .user("app")
                    .database("appdb")
                    .connectTimeout(Duration.ofSeconds(5))
                    .socketTimeout(Duration.ofSeconds(5))
                    .sslMode(SslMode.DISABLE)
                    .forceSessionDefaults(false)
                    .loadBalanceHosts(true)
                    .host(first.host(), first.port())
                    .host(second.host(), second.port())
                    .build();
            // The shuffle picks each ordering with probability 1/2; thirty connects miss a host
            // with probability 2^-29 -- effectively never, and cheap over loopback.
            for (int i = 0; i < 30; i++) {
                PgConnections.connect(config).close();
            }
            assertTrue(first.connections() > 0, "load balancing never reached the first host");
            assertTrue(second.connections() > 0, "load balancing never reached the second host");
            assertEquals(30, first.connections() + second.connections());
        }
    }

    @Test
    void withoutLoadBalancingTheFirstHostAlwaysWins() throws IOException {
        try (LoopbackPgServer first = primary();
                LoopbackPgServer second = primary()) {
            for (int i = 0; i < 5; i++) {
                PgConnections.connect(config(TargetServerType.ANY, first, second))
                        .close();
            }
            assertEquals(5, first.connections());
            assertEquals(0, second.connections());
        }
    }
}
