package com.hongzhong.shizukubridge.lib.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻量 JSON 读写工具。
 *
 * <p>仅依赖 JDK，用于本地 HTTPS 桥接服务的紧凑 JSON 请求与响应，
 * 避免为前置库引入额外的 JSON 依赖。支持对象、数组、字符串、数字、
 * 布尔值与 {@code null}，足够覆盖桥接协议。</p>
 */
public final class JsonUtil {
    private JsonUtil() {
        throw new AssertionError("No instances");
    }

    /**
     * 将 Map / List / 基础类型编码为 JSON 字符串。
     */
    public static String stringify(Object value) {
        StringBuilder out = new StringBuilder(128);
        writeValue(out, value);
        return out.toString();
    }

    /**
     * 解析 JSON 对象。解析失败或顶层不是对象时抛出 {@link IllegalArgumentException}。
     */
    public static Map<String, Object> parseObject(String json) {
        if (json == null) {
            throw new IllegalArgumentException("JSON is null");
        }
        Parser parser = new Parser(json);
        Object value = parser.parseValue();
        parser.skipWhitespace();
        if (!parser.isEnd()) {
            throw new IllegalArgumentException("Unexpected trailing JSON content");
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("JSON root must be an object");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("Invalid JSON object key");
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    public static String getString(Map<String, Object> json, String key) {
        Object value = json.get(key);
        return value instanceof String str ? str : null;
    }

    public static Double getDouble(Map<String, Object> json, String key) {
        Object value = json.get(key);
        if (value instanceof Number number) {
            double result = number.doubleValue();
            if (Double.isNaN(result) || Double.isInfinite(result)) {
                return null;
            }
            return result;
        }
        return null;
    }

    public static Long getLong(Map<String, Object> json, String key) {
        Object value = json.get(key);
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Double d) {
            if (d.isNaN() || d.isInfinite() || d != Math.rint(d)) {
                return null;
            }
            return d.longValue();
        }
        return null;
    }

    private static void writeValue(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String str) {
            writeString(out, str);
        } else if (value instanceof Boolean bool) {
            out.append(bool ? "true" : "false");
        } else if (value instanceof Number number) {
            if (number instanceof Double d && (d.isNaN() || d.isInfinite())) {
                out.append("null");
            } else {
                out.append(number);
            }
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeString(out, String.valueOf(entry.getKey()));
                out.append(':');
                writeValue(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof Iterable<?> iterable) {
            out.append('[');
            boolean first = true;
            for (Object item : iterable) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeValue(out, item);
            }
            out.append(']');
        } else {
            writeString(out, String.valueOf(value));
        }
    }

    private static void writeString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static final class Parser {
        private final String input;
        private int pos;

        private Parser(String input) {
            this.input = input;
        }

        private boolean isEnd() {
            return pos >= input.length();
        }

        private void skipWhitespace() {
            while (!isEnd()) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private Object parseValue() {
            skipWhitespace();
            if (isEnd()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = input.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue();
                map.put(key, value);
                skipWhitespace();
                if (peek('}')) {
                    pos++;
                    return map;
                }
                expect(',');
            }
        }

        private List<Object> parseArray() {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (peek(']')) {
                    pos++;
                    return list;
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (!isEnd()) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (isEnd()) {
                        throw new IllegalArgumentException("Unterminated escape sequence");
                    }
                    char escaped = input.charAt(pos++);
                    switch (escaped) {
                        case '"', '\\', '/' -> out.append(escaped);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > input.length()) {
                                throw new IllegalArgumentException("Invalid unicode escape");
                            }
                            String hex = input.substring(pos, pos + 4);
                            pos += 4;
                            try {
                                out.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException e) {
                                throw new IllegalArgumentException("Invalid unicode escape", e);
                            }
                        }
                        default -> throw new IllegalArgumentException("Invalid escape sequence");
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("Unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Object parseLiteral(String literal, Object value) {
            if (!input.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Invalid JSON literal");
            }
            pos += literal.length();
            return value;
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            if (isEnd()) {
                throw new IllegalArgumentException("Invalid JSON number");
            }
            if (input.charAt(pos) == '0') {
                pos++;
            } else if (Character.isDigit(input.charAt(pos))) {
                while (!isEnd() && Character.isDigit(input.charAt(pos))) {
                    pos++;
                }
            } else {
                throw new IllegalArgumentException("Invalid JSON number");
            }
            boolean floating = false;
            if (!isEnd() && input.charAt(pos) == '.') {
                floating = true;
                pos++;
                int digitsStart = pos;
                while (!isEnd() && Character.isDigit(input.charAt(pos))) {
                    pos++;
                }
                if (digitsStart == pos) {
                    throw new IllegalArgumentException("Invalid JSON number");
                }
            }
            if (!isEnd() && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
                floating = true;
                pos++;
                if (!isEnd() && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) {
                    pos++;
                }
                int digitsStart = pos;
                while (!isEnd() && Character.isDigit(input.charAt(pos))) {
                    pos++;
                }
                if (digitsStart == pos) {
                    throw new IllegalArgumentException("Invalid JSON number");
                }
            }
            String raw = input.substring(start, pos);
            try {
                if (floating) {
                    return Double.parseDouble(raw);
                }
                return Long.parseLong(raw);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid JSON number", e);
            }
        }

        private boolean peek(char expected) {
            return !isEnd() && input.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (isEnd() || input.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "' at position " + pos);
            }
            pos++;
        }
    }
}
