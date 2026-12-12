package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON reader and writer so that parsers can be tested off the device. */
public final class Json {
    private final String s;
    private int i;
    private int depth;

    private Json(String s) {
        this.s = s;
    }

    public static Object parse(String text) {
        Json j = new Json(text);
        Object o = j.value();
        j.ws();
        if (j.i != text.length())
            throw new IllegalArgumentException("trailing data");
        return o;
    }

    private void ws() {
        while (i < s.length() && s.charAt(i) <= ' ')
            i++;
    }

    private char peek() {
        ws();
        if (i >= s.length())
            throw new IllegalArgumentException("unexpected end of JSON");
        return s.charAt(i);
    }

    private void expect(char c) {
        if (peek() != c)
            throw new IllegalArgumentException("expected " + c + " at " + i);
        i++;
    }

    private Object value() {
        char c = peek();
        if (c == '{' || c == '[') {
            if (++depth > 64)
                throw new IllegalArgumentException("nested too deeply");
            Object o = c == '{' ? object() : array();
            depth--;
            return o;
        }
        if (c == '"')
            return string();
        if (s.startsWith("true", i)) {
            i += 4;
            return Boolean.TRUE;
        }
        if (s.startsWith("false", i)) {
            i += 5;
            return Boolean.FALSE;
        }
        if (s.startsWith("null", i)) {
            i += 4;
            return null;
        }
        int st = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0)
            i++;
        return Double.valueOf(s.substring(st, i));
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        expect('{');
        if (peek() == '}') {
            i++;
            return m;
        }
        while (true) {
            if (peek() != '"')
                throw new IllegalArgumentException("expected key at " + i);
            String k = string();
            expect(':');
            m.put(k, value());
            if (peek() == ',') {
                i++;
                continue;
            }
            expect('}');
            return m;
        }
    }

    private List<Object> array() {
        List<Object> l = new ArrayList<Object>();
        expect('[');
        if (peek() == ']') {
            i++;
            return l;
        }
        while (true) {
            l.add(value());
            if (peek() == ',') {
                i++;
                continue;
            }
            expect(']');
            return l;
        }
    }

    private String string() {
        i++;
        StringBuilder b = new StringBuilder();
        while (true) {
            if (i >= s.length())
                throw new IllegalArgumentException("unterminated string");
            char c = s.charAt(i++);
            if (c == '"')
                return b.toString();
            if (c != '\\') {
                b.append(c);
                continue;
            }
            char e = s.charAt(i++);
            if (e == 'n')
                b.append('\n');
            else if (e == 't')
                b.append('\t');
            else if (e == 'r')
                b.append('\r');
            else if (e == 'b')
                b.append('\b');
            else if (e == 'f')
                b.append('\f');
            else if (e == 'u') {
                b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                i += 4;
            } else
                b.append(e);
        }
    }

    public static String write(Object o) {
        StringBuilder b = new StringBuilder();
        write(o, b);
        return b.toString();
    }

    private static void write(Object o, StringBuilder b) {
        if (o == null) {
            b.append("null");
        } else if (o instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                if (!first)
                    b.append(',');
                first = false;
                write(String.valueOf(e.getKey()), b);
                b.append(':');
                write(e.getValue(), b);
            }
            b.append('}');
        } else if (o instanceof List) {
            b.append('[');
            boolean first = true;
            for (Object v : (List<?>) o) {
                if (!first)
                    b.append(',');
                first = false;
                write(v, b);
            }
            b.append(']');
        } else if (o instanceof Number || o instanceof Boolean) {
            b.append(o.toString());
        } else {
            String s = o.toString();
            b.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"' || c == '\\')
                    b.append('\\').append(c);
                else if (c < 32)
                    b.append(String.format(java.util.Locale.US, "\\u%04x", (int) c));
                else
                    b.append(c);
            }
            b.append('"');
        }
    }

    public static String str(Map<?, ?> m, String k, String def) {
        Object v = m.get(k);
        return v == null ? def : v.toString();
    }

    public static double num(Map<?, ?> m, String k, double def) {
        Object v = m.get(k);
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }

    public static boolean bool(Map<?, ?> m, String k, boolean def) {
        Object v = m.get(k);
        return v instanceof Boolean ? (Boolean) v : def;
    }
}
