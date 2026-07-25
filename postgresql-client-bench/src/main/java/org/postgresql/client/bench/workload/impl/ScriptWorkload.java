package org.postgresql.client.bench.workload.impl;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.postgresql.client.bench.core.BenchmarkContext;
import org.postgresql.client.bench.core.ThreadState;
import org.postgresql.client.bench.workload.Workload;
import org.postgresql.client.bench.workload.WorkloadSupport;

/**
 * A user-defined workload loaded from a SQL file (pgbench-style). The file holds
 * one or more statements separated by semicolons; lines beginning with {@code --}
 * are comments. Bind placeholders are auto-filled with generated values each
 * iteration:
 *
 * <ul>
 *   <li>{@code :id}     - random int in [0, --rows)</li>
 *   <li>{@code :int}    - random non-negative int</li>
 *   <li>{@code :long}   - random long</li>
 *   <li>{@code :double} - random double in [0, 1)</li>
 *   <li>{@code :text}   - random text of length --text-length</li>
 * </ul>
 *
 * <p>Each placeholder becomes a JDBC {@code ?} parameter, so the statement
 * exercises the driver's real prepare/bind path. One {@code runOnce} executes
 * every statement in the file in order and counts as one logical op. Statements
 * run under the connection's autocommit setting; semicolons inside string
 * literals are not supported.
 */
public final class ScriptWorkload implements Workload {

    /** Supported bind-placeholder kinds. */
    public enum Param {
        ID,
        INT,
        LONG,
        DOUBLE,
        TEXT
    }

    /** One parsed statement: SQL with {@code ?} placeholders plus its bind kinds. */
    public static final class Stmt {
        final String sql;
        final List<Param> params;

        Stmt(String sql, List<Param> params) {
            this.sql = sql;
            this.params = params;
        }
    }

    private static final Pattern PLACEHOLDER = Pattern.compile(":(\\w+)");

    private final String name;
    private final List<Stmt> model;

    private PreparedStatement[] statements;
    private int rows;
    private int textLength;

    public ScriptWorkload(String name, List<Stmt> model) {
        this.name = name;
        this.model = model;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void setup(Connection c, BenchmarkContext ctx) throws SQLException {
        this.rows = Math.max(ctx.rows, 1);
        this.textLength = ctx.textLength;
        statements = new PreparedStatement[model.size()];
        for (int i = 0; i < model.size(); i++) {
            statements[i] = c.prepareStatement(model.get(i).sql);
            WorkloadSupport.applyQueryTimeout(statements[i], ctx);
        }
    }

    @Override
    public int runOnce(Connection c, ThreadState s) throws SQLException {
        for (int i = 0; i < statements.length; i++) {
            PreparedStatement ps = statements[i];
            List<Param> params = model.get(i).params;
            for (int p = 0; p < params.size(); p++) {
                bind(ps, p + 1, params.get(p), s);
            }
            if (ps.execute()) {
                try (ResultSet rs = ps.getResultSet()) {
                    int cols = rs.getMetaData().getColumnCount();
                    while (rs.next()) {
                        for (int col = 1; col <= cols; col++) {
                            rs.getObject(col);
                        }
                    }
                }
            }
        }
        return 1;
    }

    private void bind(PreparedStatement ps, int index, Param param, ThreadState s) throws SQLException {
        switch (param) {
            case ID -> ps.setInt(index, s.random.nextInt(rows));
            case INT -> ps.setInt(index, s.random.nextInt(Integer.MAX_VALUE));
            case LONG -> ps.setLong(index, s.random.nextLong());
            case DOUBLE -> ps.setDouble(index, s.random.nextDouble());
            case TEXT -> ps.setString(index, WorkloadSupport.text(s.random, textLength));
        }
    }

    @Override
    public void teardown(Connection c) {
        if (statements != null) {
            for (PreparedStatement ps : statements) {
                if (ps != null) {
                    try {
                        ps.close();
                    } catch (SQLException ignored) {
                        // best effort
                    }
                }
            }
        }
    }

    /**
     * Parse the contents of a script file into a reusable model. Throws
     * {@link IllegalArgumentException} on an unknown placeholder or empty script.
     */
    public static List<Stmt> parse(String content) {
        StringBuilder sql = new StringBuilder();
        for (String line : content.split("\n")) {
            String trimmed = line.strip();
            if (trimmed.startsWith("--") || trimmed.isEmpty()) {
                continue;
            }
            sql.append(line).append('\n');
        }

        List<Stmt> statements = new ArrayList<>();
        for (String raw : sql.toString().split(";")) {
            String stmt = raw.strip();
            if (stmt.isEmpty()) {
                continue;
            }
            statements.add(parseStatement(stmt));
        }
        if (statements.isEmpty()) {
            throw new IllegalArgumentException("script contains no statements");
        }
        return statements;
    }

    private static Stmt parseStatement(String stmt) {
        List<Param> params = new ArrayList<>();
        Matcher m = PLACEHOLDER.matcher(stmt);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            params.add(toParam(m.group(1)));
            m.appendReplacement(out, "?");
        }
        m.appendTail(out);
        return new Stmt(out.toString(), params);
    }

    private static Param toParam(String token) {
        return switch (token.toLowerCase()) {
            case "id" -> Param.ID;
            case "int" -> Param.INT;
            case "long" -> Param.LONG;
            case "double" -> Param.DOUBLE;
            case "text" -> Param.TEXT;
            default ->
                throw new IllegalArgumentException(
                        "unknown script placeholder ':" + token + "' (use :id, :int, :long, :double, :text)");
        };
    }
}
