package dev.javabyte.report;

/**
 * Makes text that came from a sample safe to print for a person or to place in a config.
 *
 * <p>Class names, command lines, URLs and decrypted strings are chosen by the sample's author
 * and may hold any character. Printed as they are, a line break forges report lines (a fake
 * "Calls blocked by policy (0)" section, say), terminal escape sequences move the cursor,
 * recolour or retitle the terminal and can hide what was printed before, and bidirectional
 * controls reorder what the reader sees. The JSON report needs none of this: its encoder
 * escapes control characters itself.
 */
public final class Text {

    private Text() {}

    /**
     * The text on one line, with every control, line-breaking, bidirectional and invisible
     * (zero-width) character written as a {@code \}{@code uXXXX} escape.
     *
     * <p>A backslash is left as it is. So escaping twice changes nothing, but an escape cannot
     * be told from the same six characters written out by the sample; where that matters,
     * read the JSON report, which carries the exact strings.
     */
    public static String visible(String text) {
        return escape(text, false);
    }

    /** As {@link #visible}, but keeps line feeds and tabs, for text the tool itself laid out in lines. */
    public static String visibleLines(String text) {
        return escape(text, true);
    }

    private static String escape(String text, boolean keepLayout) {
        if (text == null) {
            return null;
        }
        StringBuilder safe = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean keep = keepLayout && (c == '\n' || c == '\t');
            if (!keep && (needsEscape(c) || loneSurrogate(text, i))) {
                if (safe == null) {
                    safe = new StringBuilder(text.length() + 16).append(text, 0, i);
                }
                safe.append(String.format("\\u%04x", (int) c));
            } else if (safe != null) {
                safe.append(c);
            }
        }
        return safe == null ? text : safe.toString();
    }

    /**
     * True for half of a surrogate pair with no other half next to it. Java strings may hold
     * one (obfuscators build strings from arbitrary char values), but it is not a character
     * and cannot be written as UTF-8: a strict writer fails on it and a lenient one prints
     * "?". Escaped, it survives and stays visible.
     */
    private static boolean loneSurrogate(CharSequence text, int index) {
        char c = text.charAt(index);
        if (Character.isHighSurrogate(c)) {
            return index + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(index + 1));
        }
        return Character.isLowSurrogate(c) && (index == 0 || !Character.isHighSurrogate(text.charAt(index - 1)));
    }

    /**
     * JSON text with every lone surrogate inside it written as a {@code \}{@code uXXXX} escape.
     *
     * <p>A JSON encoder passes such a char through as it is, which gives text that cannot be
     * stored as UTF-8. The escape is the same value in JSON's own notation, so a reader gets
     * back exactly the string the sample held. Lone surrogates can only occur inside string
     * values, where an escape is always allowed.
     */
    public static String jsonSafe(String json) {
        StringBuilder safe = null;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (Character.isSurrogate(c) && loneSurrogate(json, i)) {
                if (safe == null) {
                    safe = new StringBuilder(json.length() + 16).append(json, 0, i);
                }
                safe.append(String.format("\\u%04x", (int) c));
            } else if (safe != null) {
                safe.append(c);
            }
        }
        return safe == null ? json : safe.toString();
    }

    private static boolean needsEscape(char c) {
        return c < 0x20 || (c >= 0x7f && c <= 0x9f)       // C0 and C1 controls, DEL
                || c == 0x00ad                               // soft hyphen
                || (c >= 0x200b && c <= 0x200d)              // zero-width space and joiners
                || (c >= 0x2060 && c <= 0x2064)              // word joiner, invisible operators
                || c == 0x061c || c == 0x200e || c == 0x200f // bidirectional marks
                || (c >= 0x2028 && c <= 0x202e)              // line and paragraph separators, bidi embeddings
                || (c >= 0x2066 && c <= 0x2069)              // bidi isolates
                || c == 0xfeff;                              // byte order mark
    }

    /**
     * The text as a double-quoted YAML scalar. Everything outside printable ASCII is escaped,
     * so the value stays one scalar whatever it holds: a line break or a {@code #} in a sample's
     * path or class name cannot end the value and start a config key of its own.
     */
    public static String yamlString(String text) {
        StringBuilder quoted = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                quoted.append('\\').append(c);
            } else if (c >= 0x20 && c < 0x7f) {
                quoted.append(c);
            } else {
                quoted.append(String.format("\\u%04x", (int) c));
            }
        }
        return quoted.append('"').toString();
    }
}
