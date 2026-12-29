package djm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small JSON reader / writer (objects = LinkedHashMap, arrays = ArrayList, numbers = Double). No dependencies. */
final class Json {
    private Json() {}

    /* ---------------------------------------------------------------- building */
    static Map<String, Object> o(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }
    static List<Object> a(Object... v) {
        List<Object> l = new ArrayList<>(v.length);
        for (Object x : v) l.add(x);
        return l;
    }

    /* ---------------------------------------------------------------- reading values */
    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object v) { return v instanceof Map ? (Map<String, Object>) v : null; }
    @SuppressWarnings("unchecked")
    static List<Object> arr(Object v) { return v instanceof List ? (List<Object>) v : new ArrayList<>(); }
    static double num(Object v, double def) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) { try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; } }
        if (v instanceof Boolean b) return b ? 1 : 0;
        return def;
    }
    static int integer(Object v, int def) { double d = num(v, def); return Double.isFinite(d) ? (int) Math.round(d) : def; }
    static String str(Object v, String def) { return v instanceof String s ? s : v == null ? def : String.valueOf(v); }
    static boolean bool(Object v) { return v instanceof Boolean b ? b : v instanceof Number n ? n.doubleValue() != 0 : v instanceof String s && !s.isEmpty(); }
    static Object get(Object v, String... path) {
        for (String k : path) { Map<String, Object> m = obj(v); if (m == null) return null; v = m.get(k); }
        return v;
    }

    /* ---------------------------------------------------------------- writing */
    static String str(Object v) { StringBuilder b = new StringBuilder(); write(b, v, -1, 0); return b.toString(); }
    static String pretty(Object v) { StringBuilder b = new StringBuilder(); write(b, v, 1, 0); return b.toString(); }

    private static void nl(StringBuilder b, int ind, int depth) {
        if (ind < 0) return;
        b.append('\n');
        for (int i = 0; i < ind * depth; i++) b.append(' ');
    }
    private static void write(StringBuilder b, Object v, int ind, int depth) {
        if (v == null) b.append("null");
        else if (v instanceof String s) quote(b, s);
        else if (v instanceof Boolean) b.append(v);
        else if (v instanceof Number n) number(b, n.doubleValue());
        else if (v instanceof Map<?, ?> m) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) b.append(',');
                first = false;
                nl(b, ind, depth + 1);
                quote(b, String.valueOf(e.getKey()));
                b.append(':');
                if (ind >= 0) b.append(' ');
                write(b, e.getValue(), ind, depth + 1);
            }
            if (!first) nl(b, ind, depth);
            b.append('}');
        } else if (v instanceof List<?> l) {
            b.append('[');
            boolean flat = true;
            for (Object x : l) if (x instanceof Map || x instanceof List) { flat = false; break; }
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) b.append(',');
                if (!flat) nl(b, ind, depth + 1);
                write(b, l.get(i), ind, depth + 1);
            }
            if (!flat && !l.isEmpty()) nl(b, ind, depth);
            b.append(']');
        } else if (v instanceof float[] f) {
            b.append('[');
            for (int i = 0; i < f.length; i++) { if (i > 0) b.append(','); number(b, Math.round(f[i] * 1e5) / 1e5); }
            b.append(']');
        } else if (v instanceof Object[] oa) {
            write(b, java.util.Arrays.asList(oa), ind, depth);
        } else quote(b, String.valueOf(v));
    }
    private static void number(StringBuilder b, double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) b.append("null");
        else if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d);
        else b.append(d);
    }
    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        b.append('"');
    }

    /* ---------------------------------------------------------------- parsing */
    static Object parse(String s) {
        P p = new P(s);
        Object v = p.val();
        p.ws();
        if (p.i < s.length()) throw new IllegalArgumentException("JSON: лишние данные в позиции " + p.i);
        return v;
    }
    /** null instead of an exception */
    static Object tryParse(String s) { try { return s == null ? null : parse(s); } catch (RuntimeException e) { return null; } }

    private static final class P {
        final String s; int i;
        P(String s) { this.s = s; }
        void ws() { while (i < s.length() && s.charAt(i) <= ' ') i++; }
        RuntimeException bad(String what) { return new IllegalArgumentException("JSON: " + what + " в позиции " + i); }
        Object val() {
            ws();
            if (i >= s.length()) throw bad("конец текста");
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    ws();
                    if (i >= s.length() || s.charAt(i) != '"') throw bad("ожидалось имя");
                    String k = string();
                    ws();
                    if (i >= s.length() || s.charAt(i) != ':') throw bad("ожидалось «:»");
                    i++;
                    m.put(k, val());
                    ws();
                    if (i >= s.length()) throw bad("конец текста");
                    char d = s.charAt(i++);
                    if (d == '}') return m;
                    if (d != ',') throw bad("ожидалось «,»");
                }
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                ws();
                if (i < s.length() && s.charAt(i) == ']') { i++; return l; }
                while (true) {
                    l.add(val());
                    ws();
                    if (i >= s.length()) throw bad("конец текста");
                    char d = s.charAt(i++);
                    if (d == ']') return l;
                    if (d != ',') throw bad("ожидалось «,»");
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int j = i;
            while (j < s.length() && "+-0123456789.eE".indexOf(s.charAt(j)) >= 0) j++;
            if (j == i) throw bad("неожиданный символ");
            try { double d = Double.parseDouble(s.substring(i, j)); i = j; return d; } catch (NumberFormatException e) { throw bad("число"); }
        }
        String string() {
            StringBuilder b = new StringBuilder();
            i++;
            while (true) {
                if (i >= s.length()) throw bad("незакрытая строка");
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                if (i >= s.length()) throw bad("незакрытая строка");
                char e = s.charAt(i++);
                switch (e) {
                    case 'n' -> b.append('\n');
                    case 'r' -> b.append('\r');
                    case 't' -> b.append('\t');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'u' -> {
                        if (i + 4 > s.length()) throw bad("\\u");
                        try { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); } catch (NumberFormatException x) { throw bad("\\u"); }
                        i += 4;
                    }
                    default -> b.append(e);
                }
            }
        }
    }
}
