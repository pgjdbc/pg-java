package org.postgresql.client.jdbc.batch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class BatchValuesRewritersTest {

    /** A public no-arg rewriter used to exercise class-name resolution. */
    public static final class AcceptNothing implements BatchValuesRewriter {
        @Override
        public String id() {
            return "test/accept-nothing-values@1";
        }

        @Override
        public Optional<ValuesTemplate> rewrite(String sql, int parameterCount) {
            return Optional.empty();
        }
    }

    @Test
    void disabledResolvesToEmpty() {
        assertTrue(BatchValuesRewriters.resolve(BatchRewriteSetting.DISABLED).isEmpty());
    }

    @Test
    void latestResolvesToTheBuiltinInsertRewriter() {
        BatchValuesRewriter rewriter = BatchValuesRewriters.resolve(BatchRewriteSetting.fromProperty("on"))
                .orElseThrow();
        assertInstanceOf(InsertMultiValuesRewriter.class, rewriter);
        assertEquals(InsertMultiValuesRewriter.ID, rewriter.id());
    }

    @Test
    void pinnedBuiltinIdResolvesToThatBuiltin() {
        BatchValuesRewriter rewriter = BatchValuesRewriters.resolve(
                        BatchRewriteSetting.fromProperty(InsertMultiValuesRewriter.ID))
                .orElseThrow();
        assertInstanceOf(InsertMultiValuesRewriter.class, rewriter);
    }

    @Test
    void pinnedClassNameLoadsACustomRewriter() {
        BatchValuesRewriter rewriter = BatchValuesRewriters.resolve(
                        BatchRewriteSetting.fromProperty(AcceptNothing.class.getName()))
                .orElseThrow();
        assertInstanceOf(AcceptNothing.class, rewriter);
    }

    @Test
    void unknownClassNameFails() {
        assertThrows(
                IllegalArgumentException.class,
                () -> BatchValuesRewriters.resolve(BatchRewriteSetting.fromProperty("com.example.NoSuchRewriter")));
    }

    @Test
    void classThatDoesNotImplementTheSeamFails() {
        // A real, loadable class that is not a BatchValuesRewriter must be rejected, not instantiated.
        assertThrows(
                IllegalArgumentException.class,
                () -> BatchValuesRewriters.resolve(BatchRewriteSetting.fromProperty("java.lang.String")));
    }
}
