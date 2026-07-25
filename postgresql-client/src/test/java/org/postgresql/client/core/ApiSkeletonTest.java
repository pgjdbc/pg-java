package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Locks the shape of the public native API skeleton (ADR-0006). These interfaces have
 * no implementation yet; the test guards that the intended surface stays present as the
 * driver is built out.
 */
class ApiSkeletonTest {

    @Test
    void coreTypesAreInterfaces() {
        for (Class<?> type : new Class<?>[] {
            PgConnection.class,
            PgResultStream.class,
            Row.class,
            RowMetadata.class,
            ColumnMetadata.class,
            ResultSummary.class
        }) {
            assertTrue(type.isInterface(), () -> type.getSimpleName() + " should be an interface");
        }
    }

    @Test
    void connectionAndResultStreamAreAutoCloseable() {
        assertTrue(AutoCloseable.class.isAssignableFrom(PgConnection.class));
        assertTrue(AutoCloseable.class.isAssignableFrom(PgResultStream.class));
    }

    @Test
    void connectionExposesExecuteReturningAResultStream() throws NoSuchMethodException {
        assertEquals(
                PgResultStream.class,
                PgConnection.class.getMethod("execute", String.class).getReturnType());
        assertEquals(
                PgResultStream.class,
                PgConnection.class
                        .getMethod("execute", String.class, java.util.List.class)
                        .getReturnType());
    }

    @Test
    void resultStreamExposesThePullCursor() throws NoSuchMethodException {
        assertEquals(boolean.class, PgResultStream.class.getMethod("next").getReturnType());
        assertEquals(Row.class, PgResultStream.class.getMethod("currentRow").getReturnType());
        assertEquals(
                ResultSummary.class, PgResultStream.class.getMethod("summary").getReturnType());
    }

    @Test
    void rowExposesTypedGetters() throws NoSuchMethodException {
        assertEquals(String.class, Row.class.getMethod("getString", int.class).getReturnType());
        assertEquals(Integer.class, Row.class.getMethod("getInt", int.class).getReturnType());
        assertEquals(byte[].class, Row.class.getMethod("getBytes", int.class).getReturnType());
        assertEquals(boolean.class, Row.class.getMethod("isNull", int.class).getReturnType());
    }
}
