package org.postgresql.client.jdbc;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.postgresql.client.jdbc.sql.SqlLexing;

/**
 * Rebuilds the argument list of a {@code {call f(...)}} escape for the native call, keeping every
 * argument as written. A bare {@code ?} is a parameter, which may be OUT-only; any other argument
 * is an expression (a literal such as the {@code 1} in {@code f(?, 1)}, or {@code ? + 1}) whose
 * {@code ?} placeholders are IN parameters. Placeholders are numbered left to right as JDBC
 * numbers them, and renumbered {@code $1..$n} over the values actually sent.
 */
final class CallArguments {

    private CallArguments() {}

    /**
     * The native argument list (without parentheses), appending the value for each {@code $n} to
     * {@code values}. An unbound OUT-only parameter is dropped under {@code SELECT}, which does not
     * take OUT arguments, and sent as NULL under {@code CALL}, which needs one per parameter.
     */
    static String rebuild(
            String argumentText,
            boolean callMode,
            Set<Integer> outParameters,
            boolean[] bound,
            Object[] parameters,
            List<Object> values)
            throws SQLException {
        List<String> out = new ArrayList<>();
        int placeholder = 0;
        for (String argument : split(argumentText)) {
            String trimmed = strip(argument);
            if (trimmed.equals("?")) {
                placeholder++;
                if (!bound[placeholder - 1] && outParameters.contains(placeholder)) {
                    if (!callMode) {
                        continue;
                    }
                    values.add(null);
                } else {
                    values.add(requireBound(placeholder, bound, parameters));
                }
                out.add("$" + values.size());
                continue;
            }
            StringBuilder expression = new StringBuilder();
            int end = trimmed.length();
            int i = 0;
            while (i < end) {
                char c = trimmed.charAt(i);
                int next = SqlLexing.skipLexeme(trimmed, i, end);
                if (next > i) {
                    expression.append(trimmed, i, next);
                    i = next;
                } else if (c == '?' && i + 1 < end && trimmed.charAt(i + 1) == '?') {
                    expression.append('?'); // ?? is an escaped literal question mark, as in SqlParser
                    i += 2;
                } else if (c == '?') {
                    placeholder++;
                    values.add(requireBound(placeholder, bound, parameters));
                    expression.append('$').append(values.size());
                    i++;
                } else {
                    expression.append(c);
                    i++;
                }
            }
            out.add(expression.toString());
        }
        return String.join(", ", out);
    }

    /**
     * The argument without surrounding whitespace, except that one ending in a {@code --} comment
     * keeps a newline: the arguments are rejoined on one line, where the comment would otherwise run
     * on over whatever follows.
     */
    static String strip(String argument) {
        String stripped = argument.strip();
        int end = stripped.length();
        int i = 0;
        while (i < end) {
            int next = SqlLexing.skipLexeme(stripped, i, end);
            if (next == end && stripped.startsWith("--", i)) {
                return stripped + "\n";
            }
            i = next > i ? next : i + 1;
        }
        return stripped;
    }

    private static Object requireBound(int placeholder, boolean[] bound, Object[] parameters) throws SQLException {
        if (placeholder > bound.length || !bound[placeholder - 1]) {
            throw new SQLException("parameter " + placeholder + " is not set");
        }
        return parameters[placeholder - 1];
    }

    /** Splits the argument list at commas outside quotes, comments, parentheses and brackets. */
    static List<String> split(String text) {
        List<String> arguments = new ArrayList<>();
        if (text.isBlank()) {
            return arguments;
        }
        int depth = 0;
        int start = 0;
        int end = text.length();
        int i = 0;
        while (i < end) {
            int next = SqlLexing.skipLexeme(text, i, end);
            if (next > i) {
                i = next;
                continue;
            }
            char c = text.charAt(i);
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                arguments.add(text.substring(start, i));
                start = i + 1;
            }
            i++;
        }
        arguments.add(text.substring(start));
        return arguments;
    }
}
