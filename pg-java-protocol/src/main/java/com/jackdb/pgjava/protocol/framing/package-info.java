/**
 * Sans-I/O message framing for the PostgreSQL protocol.
 *
 * <p>{@link com.jackdb.pgjava.protocol.framing.FrameReader} incrementally splits a
 * byte stream into {@link com.jackdb.pgjava.protocol.framing.Frame} units,
 * tolerating fragmented input and enforcing an optional pre-read size limit;
 * {@link com.jackdb.pgjava.protocol.framing.FrameWriter} assembles outbound frames
 * with back-filled length prefixes. Neither performs I/O (ADR-0001); both operate
 * purely on in-memory byte arrays.
 */
package com.jackdb.pgjava.protocol.framing;
