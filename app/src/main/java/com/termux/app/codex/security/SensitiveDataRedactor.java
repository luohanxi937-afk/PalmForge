package app.pforge.app.codex.security;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Removes credentials and private endpoints before diagnostic text is persisted. */
public final class SensitiveDataRedactor {
    private static final Pattern API_KEY = Pattern.compile(
        "(?i)\\b(?:sk|rk|pk)-[A-Za-z0-9_-]{16,}\\b");
    private static final Pattern AUTH_HEADER = Pattern.compile(
        "(?im)\\b(authorization|proxy-authorization|x-api-key|api-key)\\s*[:=]\\s*(?:bearer\\s+)?[^\\s,;]+"
    );

    private SensitiveDataRedactor() {
    }

    public static String redact(String input, String... exactSecrets) {
        String redacted = input == null ? "" : input;
        if (exactSecrets != null) {
            for (String secret : exactSecrets) {
                if (secret == null || secret.length() < 4) continue;
                redacted = redacted.replaceAll(Pattern.quote(secret), Matcher.quoteReplacement("[REDACTED]"));
            }
        }
        redacted = API_KEY.matcher(redacted).replaceAll("[REDACTED_API_KEY]");
        return AUTH_HEADER.matcher(redacted).replaceAll("$1: [REDACTED]");
    }
}
