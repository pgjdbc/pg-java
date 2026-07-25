package org.postgresql.client.jdbc.batch;

import java.util.Optional;

/**
 * Resolves a {@link BatchRewriteSetting} (from the {@code rewriteBatchUsingArrays} connection
 * property) to a concrete {@link BatchArrayRewriter} (ADR-0014).
 *
 * <ul>
 *   <li>{@code DISABLED} -> empty (no rewriting).
 *   <li>{@code LATEST} -> the newest built-in rewriter, pinned to a fixed version so a driver
 *       upgrade never silently changes which statements are rewritten.
 *   <li>{@code PINNED} -> the built-in rewriter with that id, or, failing that, an instance of the
 *       named class (its public no-arg constructor), which must implement {@link BatchArrayRewriter}.
 * </ul>
 */
public final class BatchArrayRewriters {

    private BatchArrayRewriters() {}

    /** Resolves a setting to a rewriter, or empty when rewriting is disabled. */
    public static Optional<BatchArrayRewriter> resolve(BatchRewriteSetting setting) {
        return switch (setting.mode()) {
            case DISABLED -> Optional.empty();
            case LATEST -> Optional.of(latest());
            case PINNED -> Optional.of(pinned(setting.selector()));
        };
    }

    /** The newest built-in rewriter. "Latest" pins to this fixed version at resolution time. */
    public static BatchArrayRewriter latest() {
        return new InsertArrayRewriter();
    }

    private static BatchArrayRewriter pinned(String selector) {
        if (InsertArrayRewriter.ID.equals(selector)) {
            return new InsertArrayRewriter();
        }
        return load(selector);
    }

    /**
     * Instantiates a custom rewriter named by its fully-qualified class name via its public no-arg
     * constructor. The class's assignability to {@link BatchArrayRewriter} is checked <em>before</em>
     * the class initializer or constructor runs, so a name that does not implement the seam cannot run
     * code merely by being configured.
     */
    private static BatchArrayRewriter load(String className) {
        try {
            Class<?> clazz = Class.forName(className, false, BatchArrayRewriters.class.getClassLoader());
            if (!BatchArrayRewriter.class.isAssignableFrom(clazz)) {
                throw new IllegalArgumentException("rewriteBatchUsingArrays class " + className + " does not implement "
                        + BatchArrayRewriter.class.getName());
            }
            return (BatchArrayRewriter) clazz.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("rewriteBatchUsingArrays: unknown rewriter or class: " + className, e);
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(
                    "rewriteBatchUsingArrays class " + className + " has no public no-arg constructor", e);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(
                    "rewriteBatchUsingArrays: failed to instantiate rewriter class " + className, e);
        }
    }
}
