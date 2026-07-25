package app.pforge.app.codex.config;

public final class TomlStrings {
    private TomlStrings() {}

    public static String quote(String value) {
        String source = value == null ? "" : value;
        StringBuilder result = new StringBuilder(source.length() + 2).append('"');
        for (int index = 0; index < source.length(); index++) {
            char character = source.charAt(index);
            switch (character) {
                case '\b': result.append("\\b"); break;
                case '\t': result.append("\\t"); break;
                case '\n': result.append("\\n"); break;
                case '\f': result.append("\\f"); break;
                case '\r': result.append("\\r"); break;
                case '"': result.append("\\\""); break;
                case '\\': result.append("\\\\"); break;
                default:
                    if (character < 0x20 || character == 0x7f) {
                        result.append(String.format("\\u%04X", (int) character));
                    } else {
                        result.append(character);
                    }
            }
        }
        return result.append('"').toString();
    }
}
