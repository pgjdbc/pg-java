package org.postgresql;

import org.postgresql.jdbc.PreferQueryMode;

/**
 * The per-connection pgjdbc vendor state shared between the connection proxy
 * ({@link PgConnections}) and the {@link PGConnection} view ({@link PgConnectionImpl}): the
 * requested query mode and the connection-level defaults new statements inherit. Seeded from the
 * connection properties at connect time.
 */
final class VendorSettings {

    PreferQueryMode preferQueryMode;
    int prepareThreshold;
    int defaultFetchSize;

    VendorSettings(PreferQueryMode preferQueryMode, int prepareThreshold, int defaultFetchSize) {
        this.preferQueryMode = preferQueryMode;
        this.prepareThreshold = prepareThreshold;
        this.defaultFetchSize = defaultFetchSize;
    }

    /** pgjdbc defaults: extended protocol, threshold 5, fetch size 0 (no paging). */
    static VendorSettings defaults() {
        return new VendorSettings(PreferQueryMode.EXTENDED, PgStatements.DEFAULT_PREPARE_THRESHOLD, 0);
    }
}
