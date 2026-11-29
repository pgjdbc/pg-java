package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/**
 * The composite type name lookup interpolates the name into SQL, so the literal must stay closed
 * whatever {@code standard_conforming_strings} is: with it off, a plain {@code '...'} literal
 * treats a backslash as an escape and a name ending in one swallows the closing quote.
 */
class TypeCacheLookupTest {

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void typeNameIsSentAsAnEscapeStringLiteral() {
        List<String> queries = new ArrayList<>();
        MockServer server = new MockServer().onMessage((s, f) -> {
            queries.add(f.payloadReader().readCString());
            s.send(
                    BackendWire.rowDescription("to_regtype"),
                    BackendWire.dataRow((String) null),
                    BackendWire.commandComplete("SELECT 1"),
                    BackendWire.readyForQuery('I'));
        });
        TypeCache cache = new TypeCache(connect(server), Codecs.defaultRegistry());

        // A quoted identifier may hold anything but a lone double quote, so the escaping still matters.
        assertNull(cache.resolveComposite("\"x\\' || NULL); DROP TABLE t; --\""));
        assertEquals(List.of("SELECT pg_catalog.to_regtype(E'\"x\\\\'' || NULL); DROP TABLE t; --\"')::oid"), queries);
    }

    @Test
    void impossibleCatalogRowsFailAsPgException() {
        // typtype is NOT NULL and typbasetype an OID; a server that says otherwise is answering
        // something impossible, which must not surface as a NullPointerException or a
        // NumberFormatException.
        String[][] rows = {
            {null, "0", "0", "0", "U", "t"},
            {"d", "not-an-oid", "0", "0", "U", "t"},
            {"c", "0", null, "0", "C", "t"},
        };
        for (String[] typeRow : rows) {
            MockServer server = new MockServer()
                    .onMessage((s, f) -> s.send(
                            BackendWire.rowDescription(
                                    "typtype", "typbasetype", "typrelid", "typelem", "typcategory", "oid"),
                            BackendWire.dataRow(typeRow),
                            BackendWire.commandComplete("SELECT 1"),
                            BackendWire.readyForQuery('I')));
            TypeCache cache = new TypeCache(connect(server), Codecs.defaultRegistry());
            assertThrows(PgException.class, () -> cache.resolve(99999), Arrays.toString(typeRow));
        }
    }

    @Test
    void endlessDomainChainIsCut() {
        // Each lookup answers with a domain over a type it has not been asked about yet.
        AtomicInteger next = new AtomicInteger(100_000);
        AtomicInteger lookups = new AtomicInteger();
        MockServer server = new MockServer().onMessage((s, f) -> {
            lookups.incrementAndGet();
            s.send(
                    BackendWire.rowDescription("typtype", "typbasetype", "typrelid", "typelem", "typcategory", "oid"),
                    BackendWire.dataRow("d", Integer.toString(next.incrementAndGet()), "0", "0", "U", "t"),
                    BackendWire.commandComplete("SELECT 1"),
                    BackendWire.readyForQuery('I'));
        });
        CoreConnection connection = connect(server);
        TypeCache cache = new TypeCache(connection, Codecs.defaultRegistry());

        PgException e = assertThrows(PgException.class, () -> cache.resolve(next.get()));
        assertTrue(e.getMessage().contains("nested"), e.getMessage());
        assertEquals(TypeCache.MAX_DEPTH, lookups.get());
        assertFalse(connection.isBroken());
    }

    @Test
    void unparseableNamesAreNotSentAtAll() {
        // Before PostgreSQL 16 to_regtype raises a syntax error for these, aborting the transaction.
        List<String> queries = new ArrayList<>();
        MockServer server = new MockServer()
                .onMessage((s, f) -> queries.add(f.payloadReader().readCString()));
        TypeCache cache = new TypeCache(connect(server), Codecs.defaultRegistry());

        for (String name : new String[] {"x' || 1", "a b", "a..b", "1abc", "a.b.c.d", "\"\"", "\"open", ""}) {
            assertNull(cache.resolveComposite(name), name);
        }
        assertEquals(List.of(), queries);
    }

    @Test
    void qualifiedNameRecognizesWhatRegtypeTextProduces() {
        for (String name : new String[] {"t", "public.t", "db.public.t", "\"My Type\"", "s.\"a\"\"b\"", "t$1", "_x"}) {
            assertTrue(TypeCache.isQualifiedName(name), name);
        }
    }
}
