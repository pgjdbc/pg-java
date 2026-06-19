/**
 * Sans-I/O message framing for the PostgreSQL protocol.
 *
 * <p>{@link com.jackdb.pgjava.protocol.framing.FrameReader} incrementally splits a
 * byte stream into {@link com.jackdb.pgjava.protocol.framing.Frame} units,
 * tolerating fragmented input and enforcing an optional pre-read size limit. It
 * performs no I/O (ADR-0001); it operates purely on in-memory byte arrays.
 */
package com.jackdb.pgjava.protocol.framing;
