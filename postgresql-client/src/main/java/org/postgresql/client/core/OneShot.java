package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;

/**
 * A {@link Runnable} that runs its delegate at most once; later runs (and a null delegate) are
 * no-ops. Replaces the hand-rolled "run the hook, then null the field" pattern the result streams
 * used for their close hooks (e.g. the query-timeout disarm action). Not thread-safe: hooks run
 * on the connection's single owner thread (ADR-0005).
 */
final class OneShot implements Runnable {

    /** A shared no-op for the hook-absent case, so call sites never need a null check. */
    static final OneShot NONE = new OneShot(null);

    private @Nullable Runnable delegate;

    private OneShot(@Nullable Runnable delegate) {
        this.delegate = delegate;
    }

    /** Wraps {@code delegate} (which may be null) so {@link #run()} fires it at most once. */
    static OneShot of(@Nullable Runnable delegate) {
        return delegate == null ? NONE : new OneShot(delegate);
    }

    @Override
    public void run() {
        Runnable once = delegate;
        if (once != null) {
            delegate = null;
            once.run();
        }
    }
}
