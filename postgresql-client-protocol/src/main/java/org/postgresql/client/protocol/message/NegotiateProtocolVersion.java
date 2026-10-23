package org.postgresql.client.protocol.message;

import java.util.ArrayList;
import java.util.List;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code NegotiateProtocolVersion} ('v'): sent when the client requested a
 * minor protocol version (or protocol options) newer than the server supports. The
 * server reports the newest minor version it supports for the requested major
 * version, and the names of any startup options it did not recognize.
 *
 * <p>The driver uses this to fall back when it requested protocol 3.2 via
 * {@code protocolVersion=latest} (ADR-0004).
 *
 * @param newestMinorVersion the newest protocol version the server supports for the requested major
 *     version. The protocol documentation calls this the minor version, but servers send the whole
 *     version code ({@code major << 16 | minor}), so read it with {@code ProtocolConstants}.
 * @param unsupportedOptions names of requested protocol options the server did not
 *     recognize, in order
 */
public record NegotiateProtocolVersion(int newestMinorVersion, List<String> unsupportedOptions)
        implements BackendMessage {

    public static NegotiateProtocolVersion decode(PgReadBuffer payload) {
        int newestMinorVersion = payload.readInt();
        int optionCount = payload.readInt();
        if (optionCount < 0) {
            throw new ProtocolException("invalid unsupported-option count: " + optionCount);
        }
        // Grow the list as strings are read rather than pre-allocating from an
        // unvalidated int32 count, so a malformed large count fails fast on
        // underflow instead of over-allocating (ADR-0008).
        List<String> options = new ArrayList<>();
        for (int i = 0; i < optionCount; i++) {
            options.add(payload.readCString());
        }
        return new NegotiateProtocolVersion(newestMinorVersion, List.copyOf(options));
    }
}
