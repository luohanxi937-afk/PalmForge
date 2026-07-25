package app.pforge.app.codex.config;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TomlStringsTest {
    @Test
    public void quotesSpecialAndControlCharactersWithoutChangingStructure() {
        assertEquals("\"line\\n\\t\\\"quote\\\"\\\\end\\u0001\"",
            TomlStrings.quote("line\n\t\"quote\"\\end\u0001"));
    }

    @Test
    public void treatsNullAsEmptyString() {
        assertEquals("\"\"", TomlStrings.quote(null));
    }
}
