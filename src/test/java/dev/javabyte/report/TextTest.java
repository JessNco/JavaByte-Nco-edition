package dev.javabyte.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class TextTest {

    @Test
    void halfASurrogatePairIsEscapedAndAWholeOneIsKept() {
        assertEquals("a\\ud83db", Text.visible("a\uD83Db"));
        assertEquals("\\ude00", Text.visible("\uDE00"));
        assertEquals("end\\ud83d", Text.visible("end\uD83D"));
        String whole = "ok 😀";
        assertSame(whole, Text.visible(whole));
    }

    @Test
    void jsonWithHalfASurrogatePairCanBeStoredAsUtf8AndReadsBackTheSame() throws Exception {
        String value = "x\uDC00y 😀";
        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("v", value));
        String safe = Text.jsonSafe(json);
        // A strict encoder accepts it, where the unescaped text would be refused.
        StandardCharsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(safe));
        assertEquals(value, new com.fasterxml.jackson.databind.ObjectMapper().readTree(safe).get("v").asText());
        assertSame("{\"v\":1}", Text.jsonSafe("{\"v\":1}"));
    }
}
