package app.pforge.app.codex.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.net.URI;

public class ApiCredentialProxyTest {
    @Test
    public void mapsOnlyResponsesPathsAndPreservesQueries() throws Exception {
        assertEquals(
            "https://api.example.test/v1/responses?api-version=2026-01&stream=true",
            ApiCredentialProxy.buildForwardUri(
                "https://api.example.test/v1?api-version=2026-01",
                "/palmforge/responses?stream=true").toString());
        assertEquals(
            "https://api.example.test/custom/responses/compact",
            ApiCredentialProxy.buildForwardUri(
                "https://api.example.test/custom",
                "/palmforge/responses/compact").toString());
        assertEquals(
            "https://api.example.test/v1/models",
            ApiCredentialProxy.buildForwardUri(
                "https://api.example.test/v1",
                "/palmforge/models").toString());
        assertEquals(
            "https://api.example.test/v1/chat/completions",
            ApiCredentialProxy.buildForwardUri(
                "https://api.example.test/v1",
                "/palmforge/responses",
                "/chat/completions").toString());
    }

    @Test
    public void rejectsPathsOutsideResponsesAndTraversalSegments() {
        assertTrue(ApiCredentialProxy.isAllowedResponsePath(URI.create("/palmforge/responses")));
        assertTrue(ApiCredentialProxy.isAllowedResponsePath(URI.create("/palmforge/responses/compact")));
        assertFalse(ApiCredentialProxy.isAllowedResponsePath(URI.create("/palmforge/models")));
        assertTrue(ApiCredentialProxy.isAllowedModelPath(URI.create("/palmforge/models")));
        assertTrue(ApiCredentialProxy.isAllowedModelPath(URI.create("/palmforge/models/list")));
        assertFalse(ApiCredentialProxy.isAllowedModelPath(URI.create("/palmforge/responses")));
        assertFalse(ApiCredentialProxy.isAllowedResponsePath(
            URI.create("/palmforge/responses/%2e%2e/admin")));
    }

    @Test
    public void identifiesHopByHopHeadersCaseInsensitively() {
        assertTrue(ApiCredentialProxy.isHopByHopHeader("Connection"));
        assertTrue(ApiCredentialProxy.isHopByHopHeader("transfer-encoding"));
        assertFalse(ApiCredentialProxy.isHopByHopHeader("Content-Type"));
    }
}
