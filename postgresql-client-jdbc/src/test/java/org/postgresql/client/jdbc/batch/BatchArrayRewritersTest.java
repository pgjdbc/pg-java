package org.postgresql.client.jdbc.batch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class BatchArrayRewritersTest {

    /** A public no-arg rewriter used to exercise class-name resolution. */
    public static final class AcceptNothing implements BatchArrayRewriter {
        @Override
        public String id() {
            return "test/accept-nothing@1";
        }

        @Override
        public Optional<RewriteResult> rewrite(String sql, int parameterCount) {
            return Optional.empty();
        }
    }

    @Test
    void disabledResolvesToEmpty() {
        assertTrue(BatchArrayRewriters.resolve(BatchRewriteSetting.DISABLED).isEmpty());
    }

    @Test
    void latestResolvesToTheBuiltinInsertRewriter() {
        BatchArrayRewriter rewriter = BatchArrayRewriters.resolve(BatchRewriteSetting.fromProperty("on"))
                .orElseThrow();
        assertInstanceOf(InsertArrayRewriter.class, rewriter);
        assertEquals(InsertArrayRewriter.ID, rewriter.id());
    }

    @Test
    void pinnedBuiltinIdResolvesToThatBuiltin() {
        BatchArrayRewriter rewriter = BatchArrayRewriters.resolve(
                        BatchRewriteSetting.fromProperty(InsertArrayRewriter.ID))
                .orElseThrow();
        assertInstanceOf(InsertArrayRewriter.class, rewriter);
    }

    @Test
    void pinnedClassNameLoadsACustomRewriter() {
        BatchArrayRewriter rewriter = BatchArrayRewriters.resolve(
                        BatchRewriteSetting.fromProperty(AcceptNothing.class.getName()))
                .orElseThrow();
        assertInstanceOf(AcceptNothing.class, rewriter);
    }

    @Test
    void unknownClassNameFails() {
        assertThrows(
                IllegalArgumentException.class,
                () -> BatchArrayRewriters.resolve(BatchRewriteSetting.fromProperty("com.example.NoSuchRewriter")));
    }

    @Test
    void classThatDoesNotImplementTheSeamFails() {
        // A real, loadable class that is not a BatchArrayRewriter must be rejected, not instantiated.
        assertThrows(
                IllegalArgumentException.class,
                () -> BatchArrayRewriters.resolve(BatchRewriteSetting.fromProperty("java.lang.String")));
    }
}
