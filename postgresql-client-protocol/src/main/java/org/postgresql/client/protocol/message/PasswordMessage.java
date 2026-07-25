package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code PasswordMessage} ('p'): a null-terminated password string, used for
 * cleartext authentication (the password) and MD5 authentication (the
 * {@code "md5" + hash} string).
 *
 * <p>The password is carried as a {@code byte[]} rather than a {@code String} so the
 * caller can clear it after the message is flushed (ADR-0010). This encoder does not
 * copy the bytes; lifetime and zeroing are the caller's responsibility.
 */
public record PasswordMessage(byte[] password) implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.PASSWORD);
        PgWriteBuffer buf = writer.buffer();
        // writeCString rejects an embedded NUL rather than silently truncating the password on the
        // wire (the server reads only up to the first NUL), matching every other C-string field
        // (analysis-013 F14).
        buf.writeCString(password);
        writer.endMessage();
    }
}
