package app.pforge.app.codex.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ApiEndpointTest {
    @Test
    public void normalizesHostRootButPreservesExplicitPathsAndQueries() {
        assertEquals("https://api.example.test/v1", ApiEndpoint.normalize(" https://api.example.test/ "));
        assertEquals("https://api.example.test/custom", ApiEndpoint.normalize("https://api.example.test/custom/"));
        assertEquals("https://api.example.test?api-version=1", ApiEndpoint.normalize("https://api.example.test?api-version=1"));
        assertEquals("https://api.example.test?target=/", ApiEndpoint.normalize("https://api.example.test?target=/"));
    }

    @Test
    public void allowsHttpsAndExplicitlyAcknowledgedRemoteHttp() {
        assertTrue(ApiEndpoint.isAllowed("https://api.example.test/v1", false));
        assertTrue(ApiEndpoint.isAllowed("https://api.example.test/v1?api-version=2026-01", false));
        assertFalse(ApiEndpoint.isAllowed("http://api.example.test/v1", false));
        assertTrue(ApiEndpoint.isAllowed("http://api.example.test/v1", true));
    }

    @Test
    public void rejectsCredentialLikeUrlQueryParameters() {
        assertTrue(ApiEndpoint.hasPotentialCredentialInQuery(
            "https://api.example.test/v1?api_key=secret"));
        assertTrue(ApiEndpoint.hasPotentialCredentialInQuery(
            "https://api.example.test/v1?access%5Ftoken=secret"));
        assertFalse(ApiEndpoint.hasPotentialCredentialInQuery(
            "https://api.example.test/v1?api-version=2026-01"));
        assertFalse(ApiEndpoint.isAllowed(
            "https://api.example.test/v1?api_key=secret", false));
    }

    @Test
    public void recognizesOnlyNumericIpv4AndIpv6LoopbackHosts() {
        assertTrue(ApiEndpoint.isAllowed("http://localhost:8080/v1", false));
        assertTrue(ApiEndpoint.isAllowed("http://127.0.0.1:8080/v1", false));
        assertTrue(ApiEndpoint.isAllowed("http://127.255.255.254/v1", false));
        assertTrue(ApiEndpoint.isAllowed("http://[::1]:8080/v1", false));
        assertFalse(ApiEndpoint.isAllowed("http://127.evil.test/v1", false));
        assertFalse(ApiEndpoint.isAllowed("http://127.0.0.1.evil.test/v1", false));
        assertFalse(ApiEndpoint.isAllowed("http://127.00.0.1/v1", false));
        assertFalse(ApiEndpoint.isAllowed("http://127.0.0.999/v1", false));
    }

    @Test
    public void rejectsEmbeddedCredentialsFragmentsAndUnsupportedSchemes() {
        assertFalse(ApiEndpoint.isAllowed("https://user:secret@api.example.test/v1", false));
        assertFalse(ApiEndpoint.isAllowed("https://api.example.test/v1#secret", false));
        assertFalse(ApiEndpoint.isAllowed("ftp://api.example.test/v1", true));
        assertFalse(ApiEndpoint.isAllowed("not a url", true));
    }

    @Test
    public void validatesCustomHeaderNamesAsHttpTokens() {
        assertTrue(ApiEndpoint.isValidHeaderName("x-api-key"));
        assertTrue(ApiEndpoint.isValidHeaderName("X.Provider_Token"));
        assertFalse(ApiEndpoint.isValidHeaderName("x api key"));
        assertFalse(ApiEndpoint.isValidHeaderName("x-api-key\nInjected"));
        assertFalse(ApiEndpoint.isValidHeaderName(""));
    }

    @Test
    public void rejectsCredentialHeadersThatControlHttpFramingOrRouting() {
        assertTrue(ApiEndpoint.isSafeCredentialHeaderName("x-api-key"));
        assertTrue(ApiEndpoint.isSafeCredentialHeaderName("Authorization"));
        assertFalse(ApiEndpoint.isSafeCredentialHeaderName("Host"));
        assertFalse(ApiEndpoint.isSafeCredentialHeaderName("Content-Length"));
        assertFalse(ApiEndpoint.isSafeCredentialHeaderName("Transfer-Encoding"));
    }
}
