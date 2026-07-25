package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

/**
 * Pins the core-owned {@link Oids} re-export against the framing-layer
 * {@link org.postgresql.client.protocol.Oids} (N4.4): every {@code public static final int} constant in
 * the protocol catalog must have a same-named constant with the same value in the core catalog, so
 * the layer that lets jdbc avoid importing protocol cannot silently fall behind or drift.
 */
class CoreOidsParityTest {

    @Test
    void coreReexportsEveryProtocolOidWithTheSameValue() throws ReflectiveOperationException {
        Class<?> protocolOids = org.postgresql.client.protocol.Oids.class;
        int checked = 0;
        for (Field field : protocolOids.getDeclaredFields()) {
            if (!isPublicStaticFinalInt(field)) {
                continue;
            }
            int protocolValue = field.getInt(null);
            Field coreField = Oids.class.getDeclaredField(field.getName());
            assertEquals(
                    protocolValue,
                    coreField.getInt(null),
                    "core.Oids." + field.getName() + " must match protocol.Oids." + field.getName());
            checked++;
        }
        // Sanity: the protocol catalog is non-trivial, so the loop really exercised the re-export.
        assertEquals(true, checked >= 40, "expected to check at least 40 OID constants, saw " + checked);
    }

    private static boolean isPublicStaticFinalInt(Field field) {
        int mods = field.getModifiers();
        return field.getType() == int.class
                && Modifier.isPublic(mods)
                && Modifier.isStatic(mods)
                && Modifier.isFinal(mods);
    }
}
