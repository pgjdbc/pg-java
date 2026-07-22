package org.postgresql;

import org.postgresql.jdbc.PreferQueryMode;

/**
 * The per-connection pgjdbc vendor state shared between the connection proxy
 * ({@link CompatConnections}) and the {@link PGConnection} view ({@link CompatConnectionView}): the
 * requested query mode and the connection-level defaults new statements inherit. Seeded from the
 * connection properties at connect time.
 */
final class VendorSettings {

    /** pgjdbc's default prepare threshold: server-prepare after 5 executions. */
    static final int DEFAULT_PREPARE_THRESHOLD = 5;

    PreferQueryMode preferQueryMode;
    int prepareThreshold;
    int defaultFetchSize;
    /** pgjdbc's logServerErrorDetail: false strips server Detail/Hint from exception messages. */
    boolean logServerErrorDetail = true;

    VendorSettings(PreferQueryMode preferQueryMode, int prepareThreshold, int defaultFetchSize) {
        this.preferQueryMode = preferQueryMode;
        this.prepareThreshold = prepareThreshold;
        this.defaultFetchSize = defaultFetchSize;
    }

    /** pgjdbc defaults: extended protocol, threshold 5, fetch size 0 (no paging). */
    static VendorSettings defaults() {
        return new VendorSettings(PreferQueryMode.EXTENDED, DEFAULT_PREPARE_THRESHOLD, 0);
    }

    /**
     * pgjdbc's threshold dialect: a negative value (documented as -1) means force server
     * preparation from the FIRST execution, and pgjdbc stores and reads it back as 1.
     */
    static int normalizePrepareThreshold(int requested) {
        return requested < 0 ? 1 : requested;
    }
}
