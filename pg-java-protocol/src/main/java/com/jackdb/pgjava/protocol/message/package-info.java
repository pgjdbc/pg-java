/**
 * Typed PostgreSQL protocol message model.
 *
 * <p>{@link com.jackdb.pgjava.protocol.message.BackendMessage} is the root of the
 * decoded server-to-client messages; frontend message encoders live alongside.
 * Decoders read from a {@link com.jackdb.pgjava.protocol.buffer.PgReadBuffer} over a
 * frame payload and never perform I/O (ADR-0001). They treat server bytes as
 * untrusted: malformed input surfaces as
 * {@link com.jackdb.pgjava.protocol.ProtocolException} rather than crashing or
 * over-allocating (ADR-0008).
 */
package com.jackdb.pgjava.protocol.message;
