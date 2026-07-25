/**
 * Typed PostgreSQL protocol message model.
 *
 * <p>{@link org.postgresql.client.protocol.message.BackendMessage} is the root of the
 * decoded server-to-client messages; frontend message encoders live alongside.
 * Decoders read from a {@link org.postgresql.client.protocol.buffer.PgReadBuffer} over a
 * frame payload and never perform I/O (ADR-0001). They treat server bytes as
 * untrusted: malformed input surfaces as
 * {@link org.postgresql.client.protocol.ProtocolException} rather than crashing or
 * over-allocating (ADR-0008).
 *
 * <p><b>Identity semantics for array-bearing records (M1).</b> Records that carry
 * {@code byte[]} or {@code byte[][]} components -- for example
 * {@link org.postgresql.client.protocol.message.PasswordMessage},
 * {@link org.postgresql.client.protocol.message.DataRow},
 * {@link org.postgresql.client.protocol.message.CopyData},
 * {@link org.postgresql.client.protocol.message.BackendKeyData}, and the SASL messages --
 * use the compiler-generated record {@code equals}/{@code hashCode}, which compares those
 * array components by <em>reference identity</em>, not by content. Two such records decoded
 * from identical bytes are therefore not {@code equals}. Do not rely on record equality for
 * these types: compare the components directly (e.g. {@code assertArrayEquals} on the
 * {@code byte[]}), and do not use them as {@code HashSet}/{@code HashMap} keys expecting
 * value semantics.
 */
package org.postgresql.client.protocol.message;
