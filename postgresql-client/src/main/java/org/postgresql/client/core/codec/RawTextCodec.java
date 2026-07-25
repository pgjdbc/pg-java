package org.postgresql.client.core.codec;

/**
 * The text/raw fallback codec: it decodes any text-format value to its String form so every
 * type is at least accessible before a type-specific codec exists (ADR-0011, the MVP guarantee).
 * Raw bytes remain available through {@code Row.getBytes} regardless of this codec.
 *
 * <p>Registered as the registry fallback rather than for specific OIDs; the text-family codec
 * (C10.4) claims the actual text OIDs and the {@code String} Java type.
 */
final class RawTextCodec extends AbstractCodec<String> {

    RawTextCodec() {
        super(String.class);
    }

    @Override
    protected String decodeText(String text, CodecContext context) {
        return text;
    }
}
