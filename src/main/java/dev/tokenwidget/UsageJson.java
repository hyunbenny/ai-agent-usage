package dev.tokenwidget;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class UsageJson {
    private static final Pattern TOKEN = Pattern.compile(
            "\\s*(?:\"((?:[^\"\\\\\\p{Cntrl}]|\\\\(?:[\"\\\\/bfnrt]|u[0-9a-fA-F]{4}))*)\""
                    + "|(-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)"
                    + "|(true|false|null|[{}\\[\\],:]))");
    private static final Pattern ESCAPE = Pattern.compile("\\\\(u[0-9a-fA-F]{4}|.)");
    private final Matcher tokens;
    private final String source;
    private int offset;
    private String punctuation;
    private Object literal;

    private UsageJson(String source) {
        this.source = source;
        tokens = TOKEN.matcher(source);
    }

    static Map<?, ?> parse(String source) {
        UsageJson json = new UsageJson(source);
        json.advance();
        Object value = json.value(0);
        if (json.punctuation != null || json.literal != null || json.offset != source.length()) throw malformed();
        return object(value);
    }

    static Map<?, ?> object(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    static String text(Object value) {
        return value instanceof String string ? string : "";
    }

    private void advance() {
        punctuation = null;
        literal = null;
        if (offset == source.length()) return;
        tokens.region(offset, source.length());
        if (!tokens.lookingAt()) {
            if (!source.substring(offset).isBlank()) throw malformed();
            offset = source.length();
            return;
        }

        offset = tokens.end();
        if (tokens.group(1) != null) {
            literal = ESCAPE.matcher(tokens.group(1)).replaceAll(match -> Matcher.quoteReplacement(
                    decodeEscape(match.group(1))));
        } else if (tokens.group(2) != null) {
            literal = Double.valueOf(tokens.group(2));
        } else {
            switch (tokens.group(3)) {
                case "true" -> literal = Boolean.TRUE;
                case "false" -> literal = Boolean.FALSE;
                case "null" -> punctuation = "null";
                default -> punctuation = tokens.group(3);
            }
        }
    }

    private Object value(int depth) {
        if (depth > 64) throw malformed();
        if (take("{")) {
            Map<String, Object> values = new LinkedHashMap<>();
            if (take("}")) return values;
            do {
                if (!(literal instanceof String key)) throw malformed();
                advance();
                expect(":");
                values.put(key, value(depth + 1));
            } while (take(","));
            expect("}");
            return values;
        }
        if (take("[")) {
            List<Object> values = new ArrayList<>();
            if (take("]")) return values;
            do {
                values.add(value(depth + 1));
            } while (take(","));
            expect("]");
            return values;
        }
        if (take("null")) return null;
        if (literal == null) throw malformed();
        Object result = literal;
        advance();
        return result;
    }

    private boolean take(String token) {
        if (!token.equals(punctuation)) return false;
        advance();
        return true;
    }

    private void expect(String token) {
        if (!take(token)) throw malformed();
    }

    private static String decodeEscape(String code) {
        return switch (code) {
            case "n" -> "\n";
            case "r" -> "\r";
            case "t" -> "\t";
            case "b" -> "\b";
            case "f" -> "\f";
            default -> code.length() == 5 ? String.valueOf((char) Integer.parseInt(code.substring(1), 16)) : code;
        };
    }

    private static IllegalArgumentException malformed() {
        return new IllegalArgumentException("잘못된 JSON 응답");
    }
}
