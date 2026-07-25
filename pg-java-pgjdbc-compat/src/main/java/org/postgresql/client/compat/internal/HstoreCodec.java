package org.postgresql.client.compat.internal;

import java.util.Map;
import org.postgresql.client.core.codec.AbstractCodec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.util.HStoreConverter;

/**
 * A codec mapping one database's {@code hstore} OID onto {@code Map}, so {@code getObject} on an
 * hstore column returns the {@code Map<String, Object>} pgjdbc clients expect and result-set
 * metadata reports the type ({@link #typeName()}) and class name. hstore is an extension type, so
 * its OID is assigned per database; {@link HstoreSupport} resolves it from {@code pg_type} and
 * registers an instance on the core connection (like {@link PGobjectCodec}, text-terms only).
 */
@SuppressWarnings("rawtypes")
final class HstoreCodec extends AbstractCodec<Map> {

    HstoreCodec(int oid) {
        super(Map.class, oid);
    }

    @Override
    public String typeName() {
        return "hstore";
    }

    @Override
    protected Map decodeText(String text, CodecContext context) {
        return HStoreConverter.fromString(text);
    }

    @Override
    protected String encodeAsText(Map value, CodecContext context) {
        return HStoreConverter.toString(value);
    }
}
