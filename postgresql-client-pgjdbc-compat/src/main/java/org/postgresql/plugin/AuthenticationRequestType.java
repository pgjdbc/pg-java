package org.postgresql.plugin;

/**
 * The authentication mechanism the server requested, passed to an {@link AuthenticationPlugin} so
 * it can supply (or refuse) a credential. Mirrors pgjdbc's {@code org.postgresql.plugin
 * .AuthenticationRequestType} so plugins written for pgjdbc compile and run unchanged against this
 * compatibility layer.
 */
public enum AuthenticationRequestType {
    CLEARTEXT_PASSWORD,
    MD5_PASSWORD,
    SASL,
    GSS,
    SSPI;
}
