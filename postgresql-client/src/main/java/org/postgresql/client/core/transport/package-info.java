/**
 * Byte transports under the wire channel (ADR-0001, ADR-0009): blocking-socket TCP (with TLS
 * layering per the {@code SslMode} negotiation) and Unix-domain sockets, behind the {@link
 * org.postgresql.client.core.transport.Transport} seam the tests fake. Exported, but Experimental per
 * ADR-0020 until the SPI is deliberately committed.
 */
package org.postgresql.client.core.transport;
