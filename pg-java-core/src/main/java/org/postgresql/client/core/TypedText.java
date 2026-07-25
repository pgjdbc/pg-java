package org.postgresql.client.core;

/**
 * A parameter bound as an explicit PostgreSQL type OID with its value in the type's text form.
 * Binding a {@code TypedText} declares the parameter's type to the server (in {@code Parse}/
 * {@code Bind}) and sends the text as-is, which matters for types whose OID is not known statically
 * (extension types such as {@code hstore}, whose OID is assigned per database) or where the server
 * cannot infer the type from context (for example a bare {@code SELECT $1}). A plain {@code String}
 * binds as the configured string type (text by default); an object with no codec binds untyped.
 *
 * <p>The pgjdbc compatibility layer uses this to bind dynamically-resolved extension types; native
 * callers can bind one directly when they know the intended OID and text form.
 *
 * @param typeOid the PostgreSQL type OID to declare
 * @param text the value in the type's text representation (must not be null; bind a
 *     {@link TypedNull} for SQL NULL)
 */
public record TypedText(int typeOid, String text) {

    public TypedText {
        if (text == null) {
            throw new IllegalArgumentException("text must not be null; bind a TypedNull for SQL NULL");
        }
    }
}
