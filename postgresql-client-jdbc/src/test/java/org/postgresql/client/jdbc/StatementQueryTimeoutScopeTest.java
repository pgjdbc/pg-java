package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.RowMetadata;

/**
 * A statement's query timeout is set on the core connection just for its execute: left in place it
 * also bounded work no statement asked to bound (commits, metadata queries, type lookups).
 */
class StatementQueryTimeoutScopeTest {

    private final List<String> calls = new ArrayList<>();

    private static Object proxy(Class<?> type, java.lang.reflect.InvocationHandler handler) {
        return Proxy.newProxyInstance(
                StatementQueryTimeoutScopeTest.class.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object defaultFor(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return null;
    }

    /** A command-only result: no columns, no further results. */
    private static PgResultStream commandResult() {
        RowMetadata metadata = (RowMetadata) proxy(RowMetadata.class, (p, m, a) -> defaultFor(m.getReturnType()));
        return (PgResultStream) proxy(PgResultStream.class, (p, m, a) -> switch (m.getName()) {
            case "metadata" -> metadata;
            default -> defaultFor(m.getReturnType());
        });
    }

    private org.postgresql.client.core.PgConnection core() {
        return (org.postgresql.client.core.PgConnection)
                proxy(org.postgresql.client.core.PgConnection.class, (p, m, a) -> {
                    switch (m.getName()) {
                        case "setQueryTimeout" -> calls.add("timeout=" + a[0]);
                        case "execute" -> {
                            calls.add("execute " + Arrays.asList(a).get(0));
                            return commandResult();
                        }
                        default -> {
                            // nothing else matters here
                        }
                    }
                    return defaultFor(m.getReturnType());
                });
    }

    @Test
    void timeoutIsClearedOnceTheExecuteHasRun() throws Exception {
        PgConnectionConfig config =
                PgConnectionConfig.builder().host("h").user("app").build();
        PgConnection connection = new PgConnection(core(), config, null, null);
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(5);
            statement.execute("UPDATE t SET x = 1");
        }
        assertEquals(List.of("timeout=" + Duration.ofSeconds(5), "execute UPDATE t SET x = 1", "timeout=null"), calls);
    }
}
