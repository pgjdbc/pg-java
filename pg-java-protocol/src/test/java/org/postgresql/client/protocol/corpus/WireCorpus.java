package org.postgresql.client.protocol.corpus;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Loader for the wire-compatibility corpus (see {@code wire-corpus/README.md}).
 *
 * <p>Reads the manifest and the referenced {@code *.hex} fixtures from the test
 * classpath. Test classes across the protocol module use this rather than embedding
 * ad hoc byte arrays, so the corpus is the single growing source of ground-truth
 * fixtures (ADR-0003).
 */
public final class WireCorpus {

    private static final String ROOT = "/wire-corpus/";

    private WireCorpus() {}

    /** One manifest entry plus its decoded bytes. */
    public record Entry(String file, boolean typed, int typeByte, boolean valid, String category, byte[] bytes) {}

    /** Loads and parses every fixture listed in the manifest. */
    public static List<Entry> entries() {
        List<Entry> entries = new ArrayList<>();
        for (String line : readLines(ROOT + "manifest.tsv")) {
            String stripped = stripComment(line).strip();
            if (stripped.isEmpty()) {
                continue;
            }
            String[] columns = stripped.split("\\s+");
            if (columns.length != 5) {
                throw new IllegalStateException("malformed manifest line: " + line);
            }
            String file = columns[0];
            boolean typed = parseFraming(columns[1]);
            int typeByte = columns[2].equals("-") ? -1 : Integer.parseInt(columns[2], 16);
            boolean valid = Boolean.parseBoolean(columns[3]);
            String category = columns[4];
            entries.add(new Entry(file, typed, typeByte, valid, category, loadHex(file)));
        }
        return entries;
    }

    /** Loads a single fixture's bytes by its corpus-relative path. */
    public static byte[] loadHex(String file) {
        return parseHex(readResource(ROOT + file));
    }

    private static boolean parseFraming(String framing) {
        return switch (framing) {
            case "typed" -> true;
            case "typeless" -> false;
            default -> throw new IllegalStateException("unknown framing: " + framing);
        };
    }

    private static byte[] parseHex(String text) {
        List<Byte> bytes = new ArrayList<>();
        for (String token : stripComments(text).split("\\s+")) {
            if (!token.isEmpty()) {
                bytes.add((byte) Integer.parseInt(token, 16));
            }
        }
        byte[] out = new byte[bytes.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = bytes.get(i);
        }
        return out;
    }

    private static String stripComments(String text) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            sb.append(stripComment(line)).append('\n');
        }
        return sb.toString();
    }

    private static String stripComment(String line) {
        int hash = line.indexOf('#');
        return hash < 0 ? line : line.substring(0, hash);
    }

    private static List<String> readLines(String resource) {
        return List.of(readResource(resource).split("\n", -1));
    }

    private static String readResource(String resource) {
        try (InputStream in = WireCorpus.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("corpus resource not found: " + resource);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                int c;
                while ((c = reader.read()) != -1) {
                    sb.append((char) c);
                }
                return sb.toString();
            }
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read corpus resource: " + resource, e);
        }
    }
}
