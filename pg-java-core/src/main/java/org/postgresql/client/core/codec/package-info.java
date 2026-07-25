/**
 * The type system (ADR-0011): {@link org.postgresql.client.core.codec.Codec} implementations encode
 * parameters and decode column values between PostgreSQL wire text/binary and Java types, looked
 * up per OID or Java class through the {@link org.postgresql.client.core.codec.CodecRegistry}.
 * Built-ins cover the scalar, temporal, array, range, and composite families; applications
 * register custom codecs via the same SPI. Exported, but Experimental per ADR-0020 until the SPI
 * is deliberately committed.
 */
package org.postgresql.client.core.codec;
