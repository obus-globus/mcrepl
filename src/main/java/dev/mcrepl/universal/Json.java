package dev.mcrepl.universal;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class Json {
    private Json() {}

    static String encode(Object value) {
        StringBuilder output = new StringBuilder();
        append(output, value);
        return output.toString();
    }

    static Object decode(String text) {
        if (text == null) throw new IllegalArgumentException("JSON text is null");
        Parser parser = new Parser(text);
        Object value = parser.value(0);
        parser.space();
        if (!parser.end()) throw parser.error("unexpected trailing content");
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> decodeObject(String text) {
        Object value = decode(text);
        if (!(value instanceof Map)) throw new IllegalArgumentException("JSON root is not an object");
        return (Map<String, Object>) value;
    }

    private static void append(StringBuilder output, Object value) {
        if (value == null) {
            output.append("null");
        } else if (value instanceof Boolean || value instanceof Number) {
            output.append(value);
        } else if (value instanceof Map) {
            output.append('{');
            boolean first = true;
            for (Object rawEntry : ((Map<?, ?>) value).entrySet()) {
                Map.Entry<?, ?> entry = (Map.Entry<?, ?>) rawEntry;
                if (!first) output.append(',');
                first = false;
                string(output, String.valueOf(entry.getKey()));
                output.append(':');
                append(output, entry.getValue());
            }
            output.append('}');
        } else if (value instanceof Iterable) {
            output.append('[');
            Iterator<?> iterator = ((Iterable<?>) value).iterator();
            boolean first = true;
            while (iterator.hasNext()) {
                if (!first) output.append(',');
                first = false;
                append(output, iterator.next());
            }
            output.append(']');
        } else if (value.getClass().isArray()) {
            output.append('[');
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                if (i > 0) output.append(',');
                append(output, Array.get(value, i));
            }
            output.append(']');
        } else {
            string(output, String.valueOf(value));
        }
    }

    private static void string(StringBuilder output, String value) {
        output.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': output.append("\\\""); break;
                case '\\': output.append("\\\\"); break;
                case '\b': output.append("\\b"); break;
                case '\f': output.append("\\f"); break;
                case '\n': output.append("\\n"); break;
                case '\r': output.append("\\r"); break;
                case '\t': output.append("\\t"); break;
                default:
                    if (c < 0x20) output.append(String.format("\\u%04x", (int) c));
                    else output.append(c);
            }
        }
        output.append('"');
    }

    private static final class Parser {
        private final String text;
        private int offset;

        Parser(String text) {
            this.text = text;
        }

        Object value(int depth) {
            if (depth > 64) throw error("JSON nesting exceeds 64 levels");
            space();
            if (end()) throw error("expected a value");
            char current = text.charAt(offset);
            if (current == '{') return object(depth + 1);
            if (current == '[') return array(depth + 1);
            if (current == '"') return readString();
            if (current == 't') return literal("true", Boolean.TRUE);
            if (current == 'f') return literal("false", Boolean.FALSE);
            if (current == 'n') return literal("null", null);
            if (current == '-' || current >= '0' && current <= '9') return number();
            throw error("unexpected value token");
        }

        private Map<String, Object> object(int depth) {
            offset++;
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            space();
            if (take('}')) return result;
            while (true) {
                space();
                if (end() || text.charAt(offset) != '"') throw error("expected object key");
                String key = readString();
                space();
                if (!take(':')) throw error("expected ':' after object key");
                Object value = value(depth);
                if (result.containsKey(key)) throw error("duplicate object key: " + key);
                result.put(key, value);
                space();
                if (take('}')) return result;
                if (!take(',')) throw error("expected ',' or '}'");
            }
        }

        private List<Object> array(int depth) {
            offset++;
            List<Object> result = new ArrayList<Object>();
            space();
            if (take(']')) return result;
            while (true) {
                result.add(value(depth));
                space();
                if (take(']')) return result;
                if (!take(',')) throw error("expected ',' or ']'");
            }
        }

        private String readString() {
            offset++;
            StringBuilder result = new StringBuilder();
            while (!end()) {
                char current = text.charAt(offset++);
                if (current == '"') return result.toString();
                if (current == '\\') {
                    if (end()) throw error("unterminated string escape");
                    char escaped = text.charAt(offset++);
                    switch (escaped) {
                        case '"': result.append('"'); break;
                        case '\\': result.append('\\'); break;
                        case '/': result.append('/'); break;
                        case 'b': result.append('\b'); break;
                        case 'f': result.append('\f'); break;
                        case 'n': result.append('\n'); break;
                        case 'r': result.append('\r'); break;
                        case 't': result.append('\t'); break;
                        case 'u': result.append(unicode()); break;
                        default: throw error("invalid string escape");
                    }
                } else {
                    if (current < 0x20) throw error("unescaped control character in string");
                    result.append(current);
                }
            }
            throw error("unterminated string");
        }

        private char unicode() {
            if (offset > text.length() - 4) throw error("truncated unicode escape");
            int value = 0;
            for (int i = 0; i < 4; i++) {
                char digit = text.charAt(offset++);
                int decoded = Character.digit(digit, 16);
                if (decoded < 0) throw error("invalid unicode escape");
                value = (value << 4) | decoded;
            }
            return (char) value;
        }

        private Object literal(String token, Object value) {
            if (!text.regionMatches(offset, token, 0, token.length())) {
                throw error("invalid literal");
            }
            offset += token.length();
            return value;
        }

        private Number number() {
            int start = offset;
            take('-');
            if (take('0')) {
                if (!end() && digit(text.charAt(offset))) throw error("leading zero in number");
            } else {
                digits();
            }
            boolean decimal = false;
            if (take('.')) {
                decimal = true;
                digits();
            }
            if (!end() && (text.charAt(offset) == 'e' || text.charAt(offset) == 'E')) {
                decimal = true;
                offset++;
                if (!end() && (text.charAt(offset) == '+' || text.charAt(offset) == '-')) offset++;
                digits();
            }
            String token = text.substring(start, offset);
            try {
                if (decimal) return Double.valueOf(token);
                return Long.valueOf(token);
            } catch (NumberFormatException invalid) {
                throw error("invalid number");
            }
        }

        private void digits() {
            int start = offset;
            while (!end() && digit(text.charAt(offset))) offset++;
            if (start == offset) throw error("expected decimal digit");
        }

        private static boolean digit(char value) {
            return value >= '0' && value <= '9';
        }

        void space() {
            while (!end()) {
                char value = text.charAt(offset);
                if (value != ' ' && value != '\n' && value != '\r' && value != '\t') return;
                offset++;
            }
        }

        private boolean take(char expected) {
            if (!end() && text.charAt(offset) == expected) {
                offset++;
                return true;
            }
            return false;
        }

        boolean end() {
            return offset == text.length();
        }

        IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at JSON offset " + offset);
        }
    }
}
