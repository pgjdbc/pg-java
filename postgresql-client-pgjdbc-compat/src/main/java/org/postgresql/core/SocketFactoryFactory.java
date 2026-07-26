package org.postgresql.core;

import java.util.Properties;
import javax.net.SocketFactory;
import javax.net.ssl.SSLSocketFactory;
import org.postgresql.PGProperty;
import org.postgresql.util.ObjectFactory;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

/**
 * The compat surface for pgjdbc's internal {@code org.postgresql.core.SocketFactoryFactory}: builds
 * the {@link SocketFactory} or {@link SSLSocketFactory} a connection's properties name.
 *
 * <p>This is the standalone form ported code calls directly. The driver itself does not route
 * through here -- it resolves the same two properties in core, from its own typed configuration --
 * so a factory built by this class and one the driver builds are equal in effect but not the same
 * object.
 */
public final class SocketFactoryFactory {

    private SocketFactoryFactory() {}

    /** The {@code socketFactory} class named by {@code info}, or the JDK default when unset. */
    public static SocketFactory getSocketFactory(Properties info) throws PSQLException {
        String classname = PGProperty.SOCKET_FACTORY.getOrDefault(info);
        if (classname == null) {
            return SocketFactory.getDefault();
        }
        try {
            return ObjectFactory.instantiate(
                    SocketFactory.class, classname, info, true, PGProperty.SOCKET_FACTORY_ARG.getOrDefault(info));
        } catch (Exception e) {
            throw new PSQLException(
                    "The SocketFactory class provided " + classname + " could not be instantiated.",
                    PSQLState.CONNECTION_FAILURE,
                    e);
        }
    }

    /**
     * The {@code sslfactory} class named by {@code info}, or the JDK default when unset.
     *
     * <p>pgjdbc defaults to its own {@code LibPQFactory}, which builds the trust material from
     * {@code sslrootcert} and friends. pg-java does that inside its TLS layer (ADR-0009) rather than
     * behind an {@code SSLSocketFactory}, so an unset property yields the JDK default here and the
     * driver's own context does the certificate work. Naming {@code LibPQFactory} explicitly is
     * treated the same as leaving it unset, since that is what it meant.
     */
    public static SSLSocketFactory getSslSocketFactory(Properties info) throws PSQLException {
        String classname = PGProperty.SSL_FACTORY.getOrDefault(info);
        if (classname == null
                || "org.postgresql.ssl.LibPQFactory".equals(classname)
                || "org.postgresql.ssl.jdbc4.LibPQFactory".equals(classname)) {
            return (SSLSocketFactory) SSLSocketFactory.getDefault();
        }
        try {
            return ObjectFactory.instantiate(
                    SSLSocketFactory.class, classname, info, true, PGProperty.SSL_FACTORY_ARG.getOrDefault(info));
        } catch (Exception e) {
            throw new PSQLException(
                    "The SSLSocketFactory class provided " + classname + " could not be instantiated.",
                    PSQLState.CONNECTION_FAILURE,
                    e);
        }
    }
}
