package app.pforge.app.codex.config;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class ApiEndpoint {
    private static final Set<String> CREDENTIAL_QUERY_NAMES = new HashSet<>(Arrays.asList(
        "access-token", "access_token", "apikey", "api-key", "api_key", "auth",
        "authorization", "credential", "key", "secret", "sig", "signature", "token",
        "x-api-key"
    ));

    private ApiEndpoint() {}

    public static String normalize(String value) {
        String url = value == null ? "" : value.trim();
        try {
            URI parsed = URI.create(url);
            if (parsed.getRawQuery() != null || parsed.getRawFragment() != null) return url;
            while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
            parsed = URI.create(url);
            String path = parsed.getPath();
            if (parsed.getScheme() != null && parsed.getHost() != null
                && (path == null || path.isEmpty() || "/".equals(path))) {
                return url + "/v1";
            }
        } catch (IllegalArgumentException ignored) {
        }
        return url;
    }

    public static boolean isAllowed(String value, boolean allowInsecureRemote) {
        try {
            URI parsed = URI.create(value);
            String scheme = parsed.getScheme();
            String host = parsed.getHost();
            if (host == null || host.isEmpty() || parsed.getRawUserInfo() != null
                || parsed.getRawFragment() != null || hasCredentialQuery(parsed)) return false;
            if ("https".equalsIgnoreCase(scheme)) return true;
            if (!"http".equalsIgnoreCase(scheme)) return false;
            return allowInsecureRemote || isLoopbackHost(host);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public static boolean hasPotentialCredentialInQuery(String value) {
        try {
            return hasCredentialQuery(URI.create(value));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean hasCredentialQuery(URI uri) {
        String query = uri.getRawQuery();
        if (query == null || query.isEmpty()) return false;
        for (String field : query.split("&", -1)) {
            String rawName = field.split("=", 2)[0];
            String name;
            try {
                name = URLDecoder.decode(rawName, StandardCharsets.UTF_8.name());
            } catch (Exception ignored) {
                name = rawName;
            }
            if (CREDENTIAL_QUERY_NAMES.contains(name.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    public static boolean isValidHeaderName(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            boolean valid = character >= 'a' && character <= 'z'
                || character >= 'A' && character <= 'Z'
                || character >= '0' && character <= '9'
                || "!#$%&'*+-.^_`|~".indexOf(character) >= 0;
            if (!valid) return false;
        }
        return true;
    }

    public static boolean isSafeCredentialHeaderName(String value) {
        if (!isValidHeaderName(value)) return false;
        String normalized = value.toLowerCase(Locale.ROOT);
        return !"accept-encoding".equals(normalized)
            && !"connection".equals(normalized)
            && !"content-length".equals(normalized)
            && !"content-type".equals(normalized)
            && !"expect".equals(normalized)
            && !"host".equals(normalized)
            && !"keep-alive".equals(normalized)
            && !"proxy-authenticate".equals(normalized)
            && !"proxy-authorization".equals(normalized)
            && !"proxy-connection".equals(normalized)
            && !"te".equals(normalized)
            && !"trailer".equals(normalized)
            && !"transfer-encoding".equals(normalized)
            && !"upgrade".equals(normalized);
    }

    static boolean isLoopbackHost(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if ("localhost".equals(normalized) || "::1".equals(normalized)
            || "0:0:0:0:0:0:0:1".equals(normalized)) return true;

        String[] octets = normalized.split("\\.", -1);
        if (octets.length != 4 || !"127".equals(octets[0])) return false;
        for (String octet : octets) {
            if (octet.isEmpty() || (octet.length() > 1 && octet.charAt(0) == '0')) return false;
            for (int index = 0; index < octet.length(); index++) {
                char character = octet.charAt(index);
                if (character < '0' || character > '9') return false;
            }
            try {
                if (Integer.parseInt(octet) > 255) return false;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return true;
    }
}
