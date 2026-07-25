/**
 * Sans-I/O buffer primitives for encoding and decoding PostgreSQL wire messages.
 *
 * <p>{@link org.postgresql.client.protocol.buffer.PgWriteBuffer} is a growable,
 * big-endian write buffer with length-prefix back-fill support;
 * {@link org.postgresql.client.protocol.buffer.PgReadBuffer} is a bounded, big-endian
 * read cursor that never reads past its limit. Neither touches a socket; both
 * operate purely on in-memory {@code byte[]} (ADR-0001, ADR-0008).
 */
package org.postgresql.client.protocol.buffer;
