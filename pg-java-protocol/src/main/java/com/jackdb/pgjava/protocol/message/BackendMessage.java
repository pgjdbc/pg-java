package com.jackdb.pgjava.protocol.message;

/**
 * Marker for a decoded backend (server-to-client) protocol message.
 *
 * <p>Intentionally not yet {@code sealed}: the message model is built up across
 * Phase 2, one message type per commit. It is sealed once the full set is known, at
 * the sans-I/O decoder facade (C3.1), so callers can switch over it exhaustively.
 */
public interface BackendMessage {}
