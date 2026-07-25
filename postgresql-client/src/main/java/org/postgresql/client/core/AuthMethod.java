package org.postgresql.client.core;

import org.postgresql.client.protocol.message.AuthenticationRequest;

/**
 * The authentication method a server {@code Authentication} request corresponds to, named with
 * the same tokens libpq's {@code require_auth} uses, so the {@link RequireAuth} policy can
 * accept or reject it (ADR-0009).
 */
public enum AuthMethod {
    /** No authentication: the server accepted the connection without asking for credentials. */
    NONE("none"),
    CLEARTEXT("password"),
    MD5("md5"),
    SCRAM("scram-sha-256"),
    GSS("gss"),
    SSPI("sspi"),
    /** Any other request the driver does not perform (Kerberos, OAuth, unknown subtypes). */
    OTHER("other");

    private final String token;

    AuthMethod(String token) {
        this.token = token;
    }

    /** The libpq-style token for this method (for example {@code scram-sha-256}). */
    public String token() {
        return token;
    }

    /** The method a (non-Ok) authentication request represents. */
    public static AuthMethod of(AuthenticationRequest request) {
        return switch (request) {
            case AuthenticationRequest.CleartextPassword ignored -> CLEARTEXT;
            case AuthenticationRequest.Md5Password ignored -> MD5;
            case AuthenticationRequest.Sasl ignored -> SCRAM;
            case AuthenticationRequest.SaslContinue ignored -> SCRAM;
            case AuthenticationRequest.SaslFinal ignored -> SCRAM;
            case AuthenticationRequest.Gss ignored -> GSS;
            case AuthenticationRequest.GssContinue ignored -> GSS;
            case AuthenticationRequest.Sspi ignored -> SSPI;
            default -> OTHER;
        };
    }
}
