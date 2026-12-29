package com.haasewald.remote.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small JSON reader/writer, so the core runs the same on a phone and in desktop tests. */
public final class Json {
    private final String s;
    private int i;
    private int depth;

    private Json(String s) { this.s = s; }

    public static Object parse(String text) {
        Json j = new Json(text);
        Object v = j.value();
        j.ws();
        if (j.i != text.length()) throw j.bad();
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<String, Object>();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> arr(Object o) {
        return o instanceof List ? (List<Object>) o : new ArrayList<Object>();
    }

    public static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    public static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k < kv.length; k += 2) m.put((String) kv[k], kv[k + 1]);
        return m;
    }

    private IllegalArgumentException bad() { return new IllegalArgumentException("Bad JSON at " + i); }

    private void ws() { while (i < s.length() && s.charAt(i) <= ' ') i++; }

    private boolean eat(char c) {
        ws();
        if (i < s.length() && s.charAt(i) == c) { i++; return true; }
        return false;
    }

    private Object value() {
        ws();
        if (i >= s.length() || ++depth > 100) throw bad();
        try {
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                if (eat('}')) return m;
                do {
                    ws();
                    String k = string();
                    if (!eat(':')) throw bad();
                    m.put(k, value());
                } while (eat(','));
                if (!eat('}')) throw bad();
                return m;
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                if (eat(']')) return l;
                do l.add(value()); while (eat(','));
                if (!eat(']')) throw bad();
                return l;
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (st == i) throw bad();
            String n = s.substring(st, i);
            try { return Long.valueOf(n); } catch (NumberFormatException e) { return Double.valueOf(n); }
        } finally { depth--; }
    }

    private String string() {
        if (i >= s.length() || s.charAt(i++) != '"') throw bad();
        StringBuilder b = new StringBuilder();
        while (true) {
            if (i >= s.length()) throw bad();
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            if (i >= s.length()) throw bad();
            c = s.charAt(i++);
            switch (c) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u':
                    if (i + 4 > s.length()) throw bad();
                    b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                    break;
                default: b.append(c);
            }
        }
    }

    public static String write(Object o) {
        StringBuilder b = new StringBuilder();
        put(b, o);
        return b.toString();
    }

    private static void put(StringBuilder b, Object o) {
        if (o == null || o instanceof Number || o instanceof Boolean) { b.append(o); return; }
        if (o instanceof Map) {
            b.append('{');
            String sep = "";
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                b.append(sep); quote(b, String.valueOf(e.getKey())); b.append(':'); put(b, e.getValue()); sep = ",";
            }
            b.append('}');
            return;
        }
        if (o instanceof List) {
            b.append('[');
            String sep = "";
            for (Object v : (List<?>) o) { b.append(sep); put(b, v); sep = ","; }
            b.append(']');
            return;
        }
        quote(b, String.valueOf(o));
    }

    private static void quote(StringBuilder b, String t) {
        b.append('"');
        for (int k = 0; k < t.length(); k++) {
            char c = t.charAt(k);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20 || c == 0x2028 || c == 0x2029 || c == '<') b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }
}
