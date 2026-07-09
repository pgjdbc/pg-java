package org.postgresql.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * pgjdbc-compatible tokenizer for the text output of PostgreSQL composite-ish values (N4.3),
 * re-implemented for source compatibility with {@code org.postgresql.util.PGtokenizer}. It splits on
 * a single-character delimiter while respecting nesting of {@code ()}, {@code []}, {@code <>}, and
 * double-quoted sections, which is how the geometric types embed points inside their text forms.
 * Public pgjdbc API: client code parsing geometric or custom type output uses it directly.
 */
public class PGtokenizer {

    protected List<String> tokens = new ArrayList<>();

    /** Tokenizes {@code string} on {@code delim}, respecting bracket/quote nesting. */
    public PGtokenizer(String string, char delim) {
        tokenize(string, delim);
    }

    /**
     * Re-tokenizes this instance with a new string and delimiter, returning the token count. A
     * delimiter inside an unclosed {@code (}, {@code [}, {@code <}, or double-quoted run does not
     * split; a backslash escapes the character after it inside quoted runs.
     */
    public int tokenize(String string, char delim) {
        tokens.clear();

        // The stack tracks open nesting characters; while it is non-empty a delimiter belongs to
        // the current token rather than splitting it (e.g. the comma inside "(1,2)" of a path).
        Deque<Character> stack = new ArrayDeque<>();
        boolean skipChar = false;
        boolean inQuote = false;
        char c = (char) 0;
        int start = 0;
        for (int p = 0; p < string.length(); p++) {
            c = string.charAt(p);

            if (c == '(' || c == '[' || c == '<' || (!inQuote && !skipChar && c == '"')) {
                stack.push(c);
                if (c == '"') {
                    inQuote = true;
                    skipChar = true;
                }
            }

            if (c == ')' || c == ']' || c == '>' || (inQuote && !skipChar && c == '"')) {
                if (c == '"') {
                    // A closing quote ends everything opened since the matching opening quote:
                    // quoted content is opaque, so any brackets pushed inside it are discarded.
                    while (!stack.isEmpty() && stack.peek() != '"') {
                        stack.pop();
                    }
                    inQuote = false;
                    stack.pop();
                } else {
                    char opening =
                            switch (c) {
                                case ')' -> '(';
                                case ']' -> '[';
                                default -> '<';
                            };
                    if (!stack.isEmpty() && stack.peek() == opening) {
                        stack.pop();
                    }
                }
            }

            skipChar = c == '\\';

            if (stack.isEmpty() && c == delim) {
                tokens.add(string.substring(start, p));
                start = p + 1;
            }
        }

        if (start < string.length()) {
            tokens.add(string.substring(start));
        }
        // A trailing delimiter means one final empty token.
        if (start == string.length() && c == delim) {
            tokens.add("");
        }

        return tokens.size();
    }

    /** Returns the number of tokens. */
    public int getSize() {
        return tokens.size();
    }

    /** Returns token {@code n} (0-based). */
    public String getToken(int n) {
        return tokens.get(n);
    }

    /** Tokenizes token {@code n} with {@code delim}, for nested values such as embedded points. */
    public PGtokenizer tokenizeToken(int n, char delim) {
        return new PGtokenizer(getToken(n), delim);
    }

    /** Removes a leading {@code l} and trailing {@code t} from {@code s}, when present. */
    public static String remove(String s, String l, String t) {
        if (s.startsWith(l)) {
            s = s.substring(l.length());
        }
        if (s.endsWith(t)) {
            s = s.substring(0, s.length() - t.length());
        }
        return s;
    }

    /** Removes a leading {@code l} and trailing {@code t} from every token, when present. */
    public void remove(String l, String t) {
        for (int i = 0; i < tokens.size(); i++) {
            tokens.set(i, remove(tokens.get(i), l, t));
        }
    }

    /** Removes {@code (} and {@code )} from the ends of {@code s}. */
    public static String removePara(String s) {
        return remove(s, "(", ")");
    }

    /** Removes {@code (} and {@code )} from the ends of every token. */
    public void removePara() {
        remove("(", ")");
    }

    /** Removes {@code [} and {@code ]} from the ends of {@code s}. */
    public static String removeBox(String s) {
        return remove(s, "[", "]");
    }

    /** Removes {@code [} and {@code ]} from the ends of every token. */
    public void removeBox() {
        remove("[", "]");
    }

    /** Removes {@code <} and {@code >} from the ends of {@code s}. */
    public static String removeAngle(String s) {
        return remove(s, "<", ">");
    }

    /** Removes {@code <} and {@code >} from the ends of every token. */
    public void removeAngle() {
        remove("<", ">");
    }

    /** Removes {@code {} and {@code }} from the ends of {@code s}. */
    public static String removeCurlyBrace(String s) {
        return remove(s, "{", "}");
    }

    /** Removes {@code {} and {@code }} from the ends of every token. */
    public void removeCurlyBrace() {
        remove("{", "}");
    }
}
