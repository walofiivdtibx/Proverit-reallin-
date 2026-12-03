package com.reallin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Минимальный JSON (разбор + запись) без зависимостей. Нужен хранилищу аккаунтов и Microsoft-авторизации.
 * Типы: Map (LinkedHashMap), List, String, Long, Double, Boolean, null.
 */
final class Json {
    private Json() {}

    static final class JsonException extends Exception {
        JsonException(String m) { super(m); }
    }

    // ---------------------------------------------------------------- разбор

    static Object parse(String s) throws JsonException {
        if (s == null) throw new JsonException("empty");
        Parser p = new Parser(s);
        p.ws();
        Object v = p.value(0);
        p.ws();
        if (p.i != s.length()) throw new JsonException("trailing data at " + p.i);
        return v;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object o) { return o instanceof Map ? (Map<String, Object>) o : null; }

    @SuppressWarnings("unchecked")
    static List<Object> arr(Object o) { return o instanceof List ? (List<Object>) o : null; }

    static String str(Map<String, Object> m, String k) {
        Object v = m == null ? null : m.get(k);
        return v instanceof String s ? s : null;
    }

    static long num(Map<String, Object> m, String k, long def) {
        Object v = m == null ? null : m.get(k);
        if (v instanceof Long l) return l;
        if (v instanceof Double d) return d.longValue();
        return def;
    }

    private static final class Parser {
        final String s;
        int i;
        Parser(String s) { this.s = s; }

        void ws() { while (i < s.length() && " \t\r\n\uFEFF".indexOf(s.charAt(i)) >= 0) i++; }

        Object value(int depth) throws JsonException {
            if (depth > 64) throw new JsonException("too deep");
            if (i >= s.length()) throw new JsonException("unexpected end");
            char c = s.charAt(i);
            switch (c) {
                case '{': return object(depth);
                case '[': return array(depth);
                case '"': return string();
                case 't': lit("true"); return Boolean.TRUE;
                case 'f': lit("false"); return Boolean.FALSE;
                case 'n': lit("null"); return null;
                default: return number();
            }
        }

        void lit(String w) throws JsonException {
            if (!s.startsWith(w, i)) throw new JsonException("bad literal at " + i);
            i += w.length();
        }

        Map<String, Object> object(int depth) throws JsonException {
            Map<String, Object> m = new LinkedHashMap<>();
            i++; ws();
            if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
            while (true) {
                ws();
                if (i >= s.length() || s.charAt(i) != '"') throw new JsonException("key expected at " + i);
                String k = string();
                ws();
                if (i >= s.length() || s.charAt(i) != ':') throw new JsonException("':' expected at " + i);
                i++; ws();
                m.put(k, value(depth + 1));
                ws();
                if (i >= s.length()) throw new JsonException("unexpected end");
                char c = s.charAt(i++);
                if (c == '}') return m;
                if (c != ',') throw new JsonException("',' expected at " + (i - 1));
            }
        }

        List<Object> array(int depth) throws JsonException {
            List<Object> l = new ArrayList<>();
            i++; ws();
            if (i < s.length() && s.charAt(i) == ']') { i++; return l; }
            while (true) {
                ws();
                l.add(value(depth + 1));
                ws();
                if (i >= s.length()) throw new JsonException("unexpected end");
                char c = s.charAt(i++);
                if (c == ']') return l;
                if (c != ',') throw new JsonException("',' expected at " + (i - 1));
            }
        }

        String string() throws JsonException {
            StringBuilder sb = new StringBuilder();
            i++;
            while (true) {
                if (i >= s.length()) throw new JsonException("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c < 0x20) throw new JsonException("control char in string");
                if (c != '\\') { sb.append(c); continue; }
                if (i >= s.length()) throw new JsonException("bad escape");
                char e = s.charAt(i++);
                switch (e) {
                    case '"', '\\', '/' -> sb.append(e);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 4 > s.length()) throw new JsonException("bad \\u");
                        try { sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); }
                        catch (NumberFormatException ex) { throw new JsonException("bad \\u"); }
                        i += 4;
                    }
                    default -> throw new JsonException("bad escape \\" + e);
                }
            }
        }

        Object number() throws JsonException {
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (st == i) throw new JsonException("unexpected '" + s.charAt(i) + "' at " + i);
            String t = s.substring(st, i);
            try {
                if (t.indexOf('.') < 0 && t.indexOf('e') < 0 && t.indexOf('E') < 0) return Long.parseLong(t);
                return Double.parseDouble(t);
            } catch (NumberFormatException ex) { throw new JsonException("bad number " + t); }
        }
    }

    // ---------------------------------------------------------------- запись

    static String write(Object v, boolean pretty) {
        StringBuilder sb = new StringBuilder();
        write(sb, v, pretty, 0);
        return sb.toString();
    }

    private static void nl(StringBuilder sb, boolean pretty, int d) {
        if (!pretty) return;
        sb.append('\n');
        for (int k = 0; k < d; k++) sb.append("  ");
    }

    private static void write(StringBuilder sb, Object v, boolean pretty, int d) {
        if (v == null) sb.append("null");
        else if (v instanceof String s) quote(sb, s);
        else if (v instanceof Boolean || v instanceof Long || v instanceof Integer) sb.append(v);
        else if (v instanceof Double db) sb.append(db.isNaN() || db.isInfinite() ? "0" : db.toString());
        else if (v instanceof Map<?, ?> m) {
            if (m.isEmpty()) { sb.append("{}"); return; }
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                nl(sb, pretty, d + 1);
                quote(sb, String.valueOf(e.getKey()));
                sb.append(pretty ? ": " : ":");
                write(sb, e.getValue(), pretty, d + 1);
            }
            nl(sb, pretty, d);
            sb.append('}');
        } else if (v instanceof List<?> l) {
            if (l.isEmpty()) { sb.append("[]"); return; }
            sb.append('[');
            for (int k = 0; k < l.size(); k++) {
                if (k > 0) sb.append(',');
                nl(sb, pretty, d + 1);
                write(sb, l.get(k), pretty, d + 1);
            }
            nl(sb, pretty, d);
            sb.append(']');
        } else quote(sb, String.valueOf(v));
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }
}
