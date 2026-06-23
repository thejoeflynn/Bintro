package com.bintro.project;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * On-disk Bintro project: the footage folder + script paths plus the
 * review-table's scene assignments, so a project can be saved and reopened
 * without re-running analysis.
 *
 * <p>Serialised as a small {@code .bintro} JSON file. To stay dependency-free
 * (no JSON library — consistent with {@code SceneMatcher}'s hand-rolled JSON)
 * this class carries its own minimal writer and a tolerant recursive-descent
 * parser. Schema:
 *
 * <pre>{@code
 * {
 *   "version": 1,
 *   "name": "Neon Alley — Reel 2",
 *   "footage": "/abs/path/to/footage",
 *   "script": "/abs/path/to/script.pdf",
 *   "matches": [
 *     { "filename": "A001.mov", "sceneNumber": 3, "exportName": "03_001" }
 *   ]
 * }
 * }</pre>
 */
public final class ProjectFile {

    public static final int VERSION = 1;

    /** One saved review-table row. {@code exportName} may be blank. */
    public record Match(String filename, int sceneNumber, String exportName) {
    }

    private final String name;
    private final String footage;
    private final String script;
    private final List<Match> matches;

    public ProjectFile(String name, String footage, String script, List<Match> matches) {
        this.name = name == null ? "" : name;
        this.footage = footage;
        this.script = script;
        this.matches = matches == null ? List.of() : List.copyOf(matches);
    }

    public String name() {
        return name;
    }

    public File footageFile() {
        return footage == null || footage.isBlank() ? null : new File(footage);
    }

    public File scriptFile() {
        return script == null || script.isBlank() ? null : new File(script);
    }

    public List<Match> matches() {
        return matches;
    }

    // ── Writing ────────────────────────────────────────────────────────

    public void write(File file) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"version\": ").append(VERSION).append(",\n");
        sb.append("  \"name\": ").append(jsonString(name)).append(",\n");
        sb.append("  \"footage\": ").append(jsonString(footage)).append(",\n");
        sb.append("  \"script\": ").append(jsonString(script)).append(",\n");
        sb.append("  \"matches\": [");
        for (int i = 0; i < matches.size(); i++) {
            Match m = matches.get(i);
            sb.append(i == 0 ? "\n" : ",\n");
            sb.append("    { \"filename\": ").append(jsonString(m.filename()))
                .append(", \"sceneNumber\": ").append(m.sceneNumber())
                .append(", \"exportName\": ").append(jsonString(m.exportName()))
                .append(" }");
        }
        sb.append(matches.isEmpty() ? "]\n" : "\n  ]\n");
        sb.append("}\n");
        Files.write(file.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    // ── Reading ────────────────────────────────────────────────────────

    public static ProjectFile read(File file) throws IOException {
        String text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
        Object root = new Json(text).parseValue();
        if (!(root instanceof java.util.Map<?, ?> map)) {
            throw new IOException("Not a Bintro project file: top-level value is not an object");
        }
        String name = asString(map.get("name"));
        String footage = asString(map.get("footage"));
        String script = asString(map.get("script"));
        List<Match> matches = new ArrayList<>();
        if (map.get("matches") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof java.util.Map<?, ?> mm) {
                    String filename = asString(mm.get("filename"));
                    if (filename == null) {
                        continue;
                    }
                    int sceneNumber = asInt(mm.get("sceneNumber"));
                    String exportName = asString(mm.get("exportName"));
                    matches.add(new Match(filename, sceneNumber, exportName));
                }
            }
        }
        return new ProjectFile(name, footage, script, matches);
    }

    private static String asString(Object o) {
        return o == null ? null : o.toString();
    }

    private static int asInt(Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        if (o instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return 0;
    }

    private static String jsonString(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /**
     * Minimal recursive-descent JSON parser producing {@code Map}/{@code List}/
     * {@code String}/{@code Double}/{@code Boolean}/{@code null}. Just enough to
     * read the project schema, tolerant of hand edits and whitespace.
     */
    private static final class Json {
        private final String s;
        private int i;

        Json(String s) {
            this.s = s;
        }

        Object parseValue() throws IOException {
            skipWs();
            if (i >= s.length()) {
                throw new IOException("Unexpected end of JSON");
            }
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        private java.util.Map<String, Object> parseObject() throws IOException {
            java.util.LinkedHashMap<String, Object> map = new java.util.LinkedHashMap<>();
            expect('{');
            skipWs();
            if (peek() == '}') {
                i++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(':');
                Object value = parseValue();
                map.put(key, value);
                skipWs();
                char c = next();
                if (c == '}') {
                    break;
                }
                if (c != ',') {
                    throw new IOException("Expected ',' or '}' at " + (i - 1));
                }
            }
            return map;
        }

        private List<Object> parseArray() throws IOException {
            List<Object> list = new ArrayList<>();
            expect('[');
            skipWs();
            if (peek() == ']') {
                i++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                char c = next();
                if (c == ']') {
                    break;
                }
                if (c != ',') {
                    throw new IOException("Expected ',' or ']' at " + (i - 1));
                }
            }
            return list;
        }

        private String parseString() throws IOException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (i >= s.length()) {
                    throw new IOException("Unterminated string");
                }
                char c = s.charAt(i++);
                if (c == '"') {
                    break;
                }
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private Object parseNumber() throws IOException {
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            String num = s.substring(start, i);
            if (num.isEmpty()) {
                throw new IOException("Invalid number at " + start);
            }
            return Double.parseDouble(num);
        }

        private Boolean parseBoolean() {
            if (s.startsWith("true", i)) {
                i += 4;
                return Boolean.TRUE;
            }
            i += 5; // "false"
            return Boolean.FALSE;
        }

        private Object parseNull() {
            i += 4;
            return null;
        }

        private void skipWs() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private char peek() {
            return i < s.length() ? s.charAt(i) : '\0';
        }

        private char next() throws IOException {
            if (i >= s.length()) {
                throw new IOException("Unexpected end of JSON");
            }
            return s.charAt(i++);
        }

        private void expect(char c) throws IOException {
            skipWs();
            if (i >= s.length() || s.charAt(i) != c) {
                throw new IOException("Expected '" + c + "' at " + i);
            }
            i++;
        }
    }
}
