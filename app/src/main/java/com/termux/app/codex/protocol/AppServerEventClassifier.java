package app.pforge.app.codex.protocol;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Classifies app-server error events without depending on Android APIs. */
public final class AppServerEventClassifier {
    private static final int MAX_JSON_CHARS = 65_536;
    private static final int MAX_JSON_DEPTH = 32;
    private static final int MAX_EVIDENCE_CHARS = 32_768;
    private static final int MAX_MESSAGE_CHARS = 320;

    private static final Pattern HTTP_AUTH_STATUS_PATTERN = Pattern.compile("\\b(?:401|403)\\b");
    private static final Pattern RETRY_PROGRESS_PATTERN = Pattern.compile(
        "(?i)\\b(?:reconnecting|retrying|retry(?:\\s+attempt)?)\\D{0,16}(\\d+)\\s*/\\s*(\\d+)"
    );
    private static final Pattern RETRY_TEXT_PATTERN = Pattern.compile(
        "(?i)\\b(?:reconnecting|retrying|will\\s+retry|retry\\s+attempt)\\b"
    );
    private static final Pattern BEARER_PATTERN = Pattern.compile(
        "(?i)\\bbearer\\s+[a-z0-9._~+/=-]{6,}"
    );
    private static final Pattern API_KEY_PATTERN = Pattern.compile(
        "(?i)\\bsk-[a-z0-9_-]{6,}\\b"
    );
    private static final Pattern JWT_PATTERN = Pattern.compile(
        "\\beyJ[a-zA-Z0-9_-]{6,}\\.[a-zA-Z0-9_-]{6,}\\.[a-zA-Z0-9_-]{6,}\\b"
    );
    private static final Pattern CREDENTIAL_ASSIGNMENT_PATTERN = Pattern.compile(
        "(?i)\\b(api[-_ ]?key|x-api-key|access[-_ ]?token|authorization)\\b\\s*[:=]\\s*[^\\s,;]+"
    );
    private static final Pattern JSON_FRAGMENT_PATTERN = Pattern.compile(
        "[\\{\\[]\\s*\"[^\"]{1,80}\"\\s*:"
    );

    public enum Category {
        NONE,
        AUTH,
        TRANSPORT,
        TURN_STATE,
        RETRY,
        UNKNOWN
    }

    public static final class Classification {
        private final Set<Category> categories;
        private final String message;
        private final int retryAttempt;
        private final int retryLimit;

        private Classification(EnumSet<Category> categories, String message, int retryAttempt, int retryLimit) {
            this.categories = Collections.unmodifiableSet(EnumSet.copyOf(categories));
            this.message = message;
            this.retryAttempt = retryAttempt;
            this.retryLimit = retryLimit;
        }

        public Set<Category> getCategories() {
            return categories;
        }

        public boolean hasCategory(Category category) {
            return categories.contains(category);
        }

        public Category getPrimaryCategory() {
            if (hasCategory(Category.AUTH)) return Category.AUTH;
            if (hasCategory(Category.TURN_STATE)) return Category.TURN_STATE;
            if (hasCategory(Category.TRANSPORT)) return Category.TRANSPORT;
            if (hasCategory(Category.RETRY)) return Category.RETRY;
            if (hasCategory(Category.UNKNOWN)) return Category.UNKNOWN;
            return Category.NONE;
        }

        public boolean isError() {
            return !hasCategory(Category.NONE);
        }

        public boolean willRetry() {
            return hasCategory(Category.RETRY);
        }

        public String getMessage() {
            return message;
        }

        public int getRetryAttempt() {
            return retryAttempt;
        }

        public int getRetryLimit() {
            return retryLimit;
        }
    }

    private AppServerEventClassifier() {}

    public static Classification classify(String rawEvent) {
        ParsedEvent event = parseEvent(rawEvent);
        if (!event.error) {
            return new Classification(EnumSet.of(Category.NONE), "", -1, -1);
        }

        String evidence = event.evidence.toLowerCase(Locale.ROOT);
        EnumSet<Category> categories = EnumSet.noneOf(Category.class);

        if (isAuthError(evidence)) categories.add(Category.AUTH);
        if (isTransportError(evidence)) categories.add(Category.TRANSPORT);
        if (isTurnStateError(evidence)) categories.add(Category.TURN_STATE);

        Matcher retryProgress = RETRY_PROGRESS_PATTERN.matcher(event.evidence);
        int retryAttempt = -1;
        int retryLimit = -1;
        if (retryProgress.find()) {
            retryAttempt = parsePositiveInt(retryProgress.group(1));
            retryLimit = parsePositiveInt(retryProgress.group(2));
        }

        if (event.willRetry || retryProgress.find(0) || RETRY_TEXT_PATTERN.matcher(event.evidence).find()) {
            categories.add(Category.RETRY);
        }
        if (categories.isEmpty()) categories.add(Category.UNKNOWN);

        String message = safeDisplayMessage(event.message, categories);
        return new Classification(categories, message, retryAttempt, retryLimit);
    }

    public static String extractErrorMessage(String rawEvent) {
        return classify(rawEvent).getMessage();
    }

    private static ParsedEvent parseEvent(String rawEvent) {
        if (rawEvent == null || rawEvent.trim().isEmpty()) return ParsedEvent.none();

        String trimmed = stripBom(rawEvent.trim());
        if (!looksLikeJsonDocument(trimmed)) {
            return ParsedEvent.error(trimmed, trimmed, false);
        }

        try {
            Object parsed = new JsonParser(trimmed).parse();
            if (!(parsed instanceof Map)) return ParsedEvent.error(null, "", false);
            return inspectJsonObject(asObject(parsed));
        } catch (IllegalArgumentException ignored) {
            return ParsedEvent.error(null, "", false);
        }
    }

    private static ParsedEvent inspectJsonObject(Map<String, Object> root) {
        String method = stringValue(getIgnoreCase(root, "method"));
        Map<String, Object> params = asObject(getIgnoreCase(root, "params"));
        Map<String, Object> turn = firstObject(
            params == null ? null : getIgnoreCase(params, "turn"),
            getIgnoreCase(root, "turn")
        );

        boolean errorMethod = "error".equalsIgnoreCase(method)
            || (method != null && method.toLowerCase(Locale.ROOT).endsWith("/error"));
        boolean failedTurn = turn != null
            && "failed".equalsIgnoreCase(stringValue(getIgnoreCase(turn, "status")));
        Object topLevelError = getIgnoreCase(root, "error");
        boolean jsonRpcError = topLevelError != null;
        boolean directError = method == null
            && getIgnoreCase(root, "result") == null
            && getIgnoreCase(root, "message") instanceof String
            && (root.size() == 1
                || getIgnoreCase(root, "code") != null
                || getIgnoreCase(root, "type") != null
                || getIgnoreCase(root, "codexErrorInfo") != null
                || getIgnoreCase(root, "codex_error_info") != null);

        if (!errorMethod && !failedTurn && !jsonRpcError && !directError) return ParsedEvent.none();

        List<Object> scopes = new ArrayList<>();
        if (failedTurn) addScope(scopes, getIgnoreCase(turn, "error"));
        if (params != null) addScope(scopes, getIgnoreCase(params, "error"));
        addScope(scopes, topLevelError);
        if (errorMethod && params != null) addScope(scopes, params);
        if (directError) addScope(scopes, root);

        String message = null;
        for (Object scope : scopes) {
            message = findMessage(scope, 0);
            if (!isBlank(message)) break;
        }

        boolean willRetry = readBoolean(params, "willRetry", "will_retry");
        for (Object scope : scopes) {
            if (scope instanceof Map
                && readBoolean(asObject(scope), "willRetry", "will_retry")) {
                willRetry = true;
            }
        }

        StringBuilder evidence = new StringBuilder();
        for (Object scope : scopes) collectEvidence(scope, evidence, 0);
        if (!isBlank(message)) appendEvidence(evidence, message);

        return ParsedEvent.error(message, evidence.toString(), willRetry);
    }

    private static boolean isAuthError(String evidence) {
        return evidence.contains("api_key_required")
            || evidence.contains("api key is required")
            || evidence.contains("missing api key")
            || evidence.contains("invalid api key")
            || evidence.contains("incorrect api key")
            || evidence.contains("authentication_error")
            || evidence.contains("authentication failed")
            || evidence.contains("authorization failed")
            || evidence.contains("unauthorized")
            || evidence.contains("not authorized")
            || evidence.contains("invalid bearer")
            || evidence.contains("expired token")
            || HTTP_AUTH_STATUS_PATTERN.matcher(evidence).find();
    }

    private static boolean isTransportError(String evidence) {
        return evidence.contains("responsestreamdisconnected")
            || evidence.contains("response_stream_disconnected")
            || evidence.contains("responsestreamconnectionfailed")
            || evidence.contains("response_stream_connection_failed")
            || evidence.contains("httpconnectionfailed")
            || evidence.contains("http_connection_failed")
            || evidence.contains("stream disconnected before completion")
            || evidence.contains("error decoding response body")
            || evidence.contains("connection reset")
            || evidence.contains("connection refused")
            || evidence.contains("connection closed")
            || evidence.contains("connection aborted")
            || evidence.contains("network is unreachable")
            || evidence.contains("dns error")
            || evidence.contains("timed out")
            || evidence.contains("timeout")
            || evidence.contains("error sending request")
            || evidence.contains("reconnecting");
    }

    private static boolean isTurnStateError(String evidence) {
        return evidence.contains("expected active turn id")
            || evidence.contains("no active turn to steer")
            || evidence.contains("no active turn to interrupt")
            || evidence.contains("active turn id mismatch")
            || evidence.contains("active turn mismatch")
            || evidence.contains("turn id does not match")
            || evidence.contains("turn_id does not match");
    }

    private static String safeDisplayMessage(String candidate, Set<Category> categories) {
        String message = unwrapJsonMessage(candidate);
        if (isBlank(message)) return fallbackMessage(categories);

        message = removeControlCharacters(message);
        message = BEARER_PATTERN.matcher(message).replaceAll("Bearer [REDACTED]");
        message = API_KEY_PATTERN.matcher(message).replaceAll("[REDACTED]");
        message = JWT_PATTERN.matcher(message).replaceAll("[REDACTED]");
        message = redactCredentialAssignments(message);
        message = message.replaceAll("\\s+", " ").trim();

        if (message.isEmpty() || looksLikeJsonDocument(message) || JSON_FRAGMENT_PATTERN.matcher(message).find()) {
            return fallbackMessage(categories);
        }
        return truncate(message, MAX_MESSAGE_CHARS);
    }

    private static String unwrapJsonMessage(String candidate) {
        if (isBlank(candidate)) return null;
        String current = stripBom(candidate.trim());
        for (int depth = 0; depth < 3 && looksLikeJsonDocument(current); depth++) {
            try {
                Object parsed = new JsonParser(current).parse();
                String nested = findMessage(parsed, 0);
                if (isBlank(nested) || nested.equals(current)) return null;
                current = nested.trim();
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return looksLikeJsonDocument(current) ? null : current;
    }

    private static String redactCredentialAssignments(String message) {
        Matcher matcher = CREDENTIAL_ASSIGNMENT_PATTERN.matcher(message);
        StringBuffer output = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(output, Matcher.quoteReplacement(matcher.group(1) + "=[REDACTED]"));
        }
        matcher.appendTail(output);
        return output.toString();
    }

    private static String fallbackMessage(Set<Category> categories) {
        if (categories.contains(Category.AUTH)) {
            return "Authentication failed. Check the API key and authentication settings.";
        }
        if (categories.contains(Category.TURN_STATE)) {
            return "The task state is out of sync. Refresh the task and try again.";
        }
        if (categories.contains(Category.TRANSPORT)) {
            return "The API connection was interrupted. Check the network and try again.";
        }
        if (categories.contains(Category.RETRY)) {
            return "The request failed temporarily and is being retried.";
        }
        return "The request failed without a safe error message.";
    }

    private static String findMessage(Object value, int depth) {
        if (value == null || depth > 8) return null;
        if (value instanceof String) return (String) value;
        if (value instanceof List) {
            for (Object item : asList(value)) {
                String nested = findMessage(item, depth + 1);
                if (!isBlank(nested)) return nested;
            }
            return null;
        }
        if (!(value instanceof Map)) return null;

        Map<String, Object> object = asObject(value);
        String[] nestedKeys = {"error", "cause", "data", "response", "body"};
        for (String key : nestedKeys) {
            Object nestedValue = getIgnoreCase(object, key);
            if (nestedValue != null) {
                String nested = findMessage(nestedValue, depth + 1);
                if (!isBlank(nested)) return nested;
            }
        }

        String[] messageKeys = {"message", "error_description", "errorDescription", "detail"};
        for (String key : messageKeys) {
            String message = stringValue(getIgnoreCase(object, key));
            if (!isBlank(message)) return message;
        }
        return null;
    }

    private static void collectEvidence(Object value, StringBuilder output, int depth) {
        if (value == null || depth > 10 || output.length() >= MAX_EVIDENCE_CHARS) return;
        if (value instanceof Map) {
            for (Map.Entry<String, Object> entry : asObject(value).entrySet()) {
                appendEvidence(output, entry.getKey());
                collectEvidence(entry.getValue(), output, depth + 1);
                if (output.length() >= MAX_EVIDENCE_CHARS) return;
            }
            return;
        }
        if (value instanceof List) {
            for (Object item : asList(value)) {
                collectEvidence(item, output, depth + 1);
                if (output.length() >= MAX_EVIDENCE_CHARS) return;
            }
            return;
        }
        appendEvidence(output, String.valueOf(value));
    }

    private static void appendEvidence(StringBuilder output, String value) {
        if (isBlank(value) || output.length() >= MAX_EVIDENCE_CHARS) return;
        if (output.length() > 0) output.append(' ');
        int remaining = MAX_EVIDENCE_CHARS - output.length();
        output.append(value, 0, Math.min(value.length(), remaining));
    }

    private static void addScope(List<Object> scopes, Object scope) {
        if (scope != null) scopes.add(scope);
    }

    private static Object getIgnoreCase(Map<String, Object> object, String key) {
        if (object == null) return null;
        if (object.containsKey(key)) return object.get(key);
        for (Map.Entry<String, Object> entry : object.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) return entry.getValue();
        }
        return null;
    }

    private static boolean readBoolean(Map<String, Object> object, String... keys) {
        if (object == null) return false;
        for (String key : keys) {
            Object value = getIgnoreCase(object, key);
            if (Boolean.TRUE.equals(value)) return true;
        }
        return false;
    }

    private static String stringValue(Object value) {
        return value instanceof String ? (String) value : null;
    }

    @SafeVarargs
    private static Map<String, Object> firstObject(Object... values) {
        for (Object value : values) {
            if (value instanceof Map) return asObject(value);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object value) {
        return (List<Object>) value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String stripBom(String value) {
        return !value.isEmpty() && value.charAt(0) == '\uFEFF' ? value.substring(1) : value;
    }

    private static boolean looksLikeJsonDocument(String value) {
        if (value == null) return false;
        String trimmed = stripBom(value.trim());
        return trimmed.startsWith("{") || trimmed.startsWith("[");
    }

    private static String removeControlCharacters(String value) {
        StringBuilder cleaned = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character == '\r' || character == '\n' || character == '\t') {
                cleaned.append(' ');
            } else if (!Character.isISOControl(character)) {
                cleaned.append(character);
            }
        }
        return cleaned.toString();
    }

    private static String truncate(String value, int maxLength) {
        if (value.length() <= maxLength) return value;
        int end = maxLength - 3;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + "...";
    }

    private static int parsePositiveInt(String value) {
        try {
            int parsed = Integer.parseInt(value);
            return parsed >= 0 ? parsed : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static final class ParsedEvent {
        final boolean error;
        final String message;
        final String evidence;
        final boolean willRetry;

        private ParsedEvent(boolean error, String message, String evidence, boolean willRetry) {
            this.error = error;
            this.message = message;
            this.evidence = evidence == null ? "" : evidence;
            this.willRetry = willRetry;
        }

        static ParsedEvent none() {
            return new ParsedEvent(false, null, "", false);
        }

        static ParsedEvent error(String message, String evidence, boolean willRetry) {
            return new ParsedEvent(true, message, evidence, willRetry);
        }
    }

    private static final class JsonParser {
        private final String input;
        private int index;

        JsonParser(String input) {
            if (input.length() > MAX_JSON_CHARS) throw new IllegalArgumentException("JSON input is too large");
            this.input = input;
        }

        Object parse() {
            skipWhitespace();
            Object value = readValue(0);
            skipWhitespace();
            if (index != input.length()) throw error("Unexpected trailing content");
            return value;
        }

        private Object readValue(int depth) {
            if (depth > MAX_JSON_DEPTH) throw error("JSON nesting is too deep");
            if (index >= input.length()) throw error("Unexpected end of JSON");

            char character = input.charAt(index);
            if (character == '{') return readObject(depth + 1);
            if (character == '[') return readArray(depth + 1);
            if (character == '"') return readString();
            if (character == 't') return readLiteral("true", Boolean.TRUE);
            if (character == 'f') return readLiteral("false", Boolean.FALSE);
            if (character == 'n') return readLiteral("null", null);
            if (character == '-' || isDigit(character)) return readNumber();
            throw error("Unexpected JSON token");
        }

        private Map<String, Object> readObject(int depth) {
            expect('{');
            skipWhitespace();
            Map<String, Object> object = new LinkedHashMap<>();
            if (consume('}')) return object;

            while (true) {
                skipWhitespace();
                if (index >= input.length() || input.charAt(index) != '"') {
                    throw error("Expected an object key");
                }
                String key = readString();
                skipWhitespace();
                expect(':');
                skipWhitespace();
                object.put(key, readValue(depth));
                skipWhitespace();
                if (consume('}')) return object;
                expect(',');
            }
        }

        private List<Object> readArray(int depth) {
            expect('[');
            skipWhitespace();
            List<Object> array = new ArrayList<>();
            if (consume(']')) return array;

            while (true) {
                skipWhitespace();
                array.add(readValue(depth));
                skipWhitespace();
                if (consume(']')) return array;
                expect(',');
            }
        }

        private String readString() {
            expect('"');
            StringBuilder value = new StringBuilder();
            while (index < input.length()) {
                char character = input.charAt(index++);
                if (character == '"') return value.toString();
                if (character == '\\') {
                    if (index >= input.length()) throw error("Incomplete JSON escape");
                    char escaped = input.charAt(index++);
                    switch (escaped) {
                        case '"': value.append('"'); break;
                        case '\\': value.append('\\'); break;
                        case '/': value.append('/'); break;
                        case 'b': value.append('\b'); break;
                        case 'f': value.append('\f'); break;
                        case 'n': value.append('\n'); break;
                        case 'r': value.append('\r'); break;
                        case 't': value.append('\t'); break;
                        case 'u': value.append(readUnicodeEscape()); break;
                        default: throw error("Unsupported JSON escape");
                    }
                } else {
                    if (character < 0x20) throw error("Unescaped control character");
                    value.append(character);
                }
            }
            throw error("Unterminated JSON string");
        }

        private char readUnicodeEscape() {
            if (index + 4 > input.length()) throw error("Incomplete Unicode escape");
            int value = 0;
            for (int count = 0; count < 4; count++) {
                int digit = Character.digit(input.charAt(index++), 16);
                if (digit < 0) throw error("Invalid Unicode escape");
                value = (value << 4) | digit;
            }
            return (char) value;
        }

        private Object readLiteral(String literal, Object value) {
            if (!input.regionMatches(index, literal, 0, literal.length())) {
                throw error("Invalid JSON literal");
            }
            index += literal.length();
            return value;
        }

        private BigDecimal readNumber() {
            int start = index;
            consume('-');
            if (consume('0')) {
                if (index < input.length() && isDigit(input.charAt(index))) {
                    throw error("Leading zero in JSON number");
                }
            } else {
                readDigits();
            }
            if (consume('.')) readDigits();
            if (index < input.length() && (input.charAt(index) == 'e' || input.charAt(index) == 'E')) {
                index++;
                if (index < input.length() && (input.charAt(index) == '+' || input.charAt(index) == '-')) index++;
                readDigits();
            }
            try {
                return new BigDecimal(input.substring(start, index));
            } catch (NumberFormatException error) {
                throw error("Invalid JSON number");
            }
        }

        private void readDigits() {
            int start = index;
            while (index < input.length() && isDigit(input.charAt(index))) index++;
            if (start == index) throw error("Expected a digit");
        }

        private void skipWhitespace() {
            while (index < input.length()) {
                char character = input.charAt(index);
                if (character != ' ' && character != '\t' && character != '\r' && character != '\n') return;
                index++;
            }
        }

        private boolean consume(char expected) {
            if (index < input.length() && input.charAt(index) == expected) {
                index++;
                return true;
            }
            return false;
        }

        private void expect(char expected) {
            if (!consume(expected)) throw error("Expected '" + expected + "'");
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at position " + index);
        }

        private static boolean isDigit(char character) {
            return character >= '0' && character <= '9';
        }
    }
}
