package org.postgresql.client.jdbc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.SQLXML;
import javax.xml.transform.Result;
import javax.xml.transform.Source;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

/**
 * A simple {@link SQLXML} (C23.16) backed by an in-memory XML string. Read instances wrap an
 * {@code xml} column's text; {@code createSQLXML} returns an empty one the application writes into
 * via {@link #setString}, {@link #setCharacterStream}, or a {@link StreamResult}.
 */
final class PgSQLXML implements SQLXML {

    private String value;
    private boolean freed;
    private StringWriter pendingWriter;
    private ByteArrayOutputStream pendingStream;

    PgSQLXML(String value) {
        this.value = value;
    }

    String value() {
        flushPending();
        return value;
    }

    private void flushPending() {
        if (pendingWriter != null) {
            value = pendingWriter.toString();
            pendingWriter = null;
        }
        if (pendingStream != null) {
            value = pendingStream.toString(StandardCharsets.UTF_8);
            pendingStream = null;
        }
    }

    private void checkReadable() throws SQLException {
        if (freed) {
            throw new SQLException("SQLXML has been freed");
        }
        flushPending();
        if (value == null) {
            throw new SQLException("SQLXML value has not been set");
        }
    }

    @Override
    public String getString() throws SQLException {
        checkReadable();
        return value;
    }

    @Override
    public void setString(String value) throws SQLException {
        if (freed) {
            throw new SQLException("SQLXML has been freed");
        }
        this.value = value;
    }

    @Override
    public Reader getCharacterStream() throws SQLException {
        checkReadable();
        return new StringReader(value);
    }

    @Override
    public InputStream getBinaryStream() throws SQLException {
        checkReadable();
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Writer setCharacterStream() throws SQLException {
        if (freed) {
            throw new SQLException("SQLXML has been freed");
        }
        pendingWriter = new StringWriter();
        return pendingWriter;
    }

    @Override
    public OutputStream setBinaryStream() throws SQLException {
        if (freed) {
            throw new SQLException("SQLXML has been freed");
        }
        pendingStream = new ByteArrayOutputStream();
        return pendingStream;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Source> T getSource(Class<T> sourceClass) throws SQLException {
        checkReadable();
        if (sourceClass == null || sourceClass == StreamSource.class) {
            return (T) new StreamSource(new StringReader(value));
        }
        throw new SQLException("unsupported Source class: " + sourceClass.getName());
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Result> T setResult(Class<T> resultClass) throws SQLException {
        if (freed) {
            throw new SQLException("SQLXML has been freed");
        }
        if (resultClass == null || resultClass == StreamResult.class) {
            pendingWriter = new StringWriter();
            return (T) new StreamResult(pendingWriter);
        }
        throw new SQLException("unsupported Result class: " + resultClass.getName());
    }

    @Override
    public void free() {
        freed = true;
        value = null;
        pendingWriter = null;
        pendingStream = null;
    }
}
