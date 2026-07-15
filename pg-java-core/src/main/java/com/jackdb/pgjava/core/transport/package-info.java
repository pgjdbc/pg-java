/**
 * Byte transports under the wire channel (ADR-0001, ADR-0009): blocking-socket TCP (with TLS
 * layering per the {@code SslMode} negotiation) and Unix-domain sockets, behind the {@link
 * com.jackdb.pgjava.core.transport.Transport} seam the tests fake. Exported, but Experimental per
 * ADR-0020 until the SPI is deliberately committed.
 */
package com.jackdb.pgjava.core.transport;
