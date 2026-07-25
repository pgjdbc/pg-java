/**
 * Sans-I/O message framing for the PostgreSQL protocol.
 *
 * <p>{@link org.postgresql.client.protocol.framing.FrameReader} incrementally splits a
 * byte stream into {@link org.postgresql.client.protocol.framing.Frame} units,
 * tolerating fragmented input and enforcing an optional pre-read size limit;
 * {@link org.postgresql.client.protocol.framing.FrameWriter} assembles outbound frames
 * with back-filled length prefixes. Neither performs I/O (ADR-0001); both operate
 * purely on in-memory byte arrays.
 */
package org.postgresql.client.protocol.framing;
