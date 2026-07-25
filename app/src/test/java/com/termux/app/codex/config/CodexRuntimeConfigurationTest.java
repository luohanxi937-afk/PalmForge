package app.pforge.app.codex.config;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CodexRuntimeConfigurationTest {
    @Test
    public void rendersOnlyTheLocalProxyAndEphemeralTokenEnvironment() {
        String configuration = CodexRuntimeConfiguration.render(
            "gpt-test",
            "http://127.0.0.1:32100/palmforge");

        assertTrue(configuration.contains("http://127.0.0.1:32100/palmforge"));
        assertTrue(configuration.contains("PALMFORGE_PROXY_TOKEN"));
        assertFalse(configuration.contains("PALMFORGE_API_KEY"));
        assertFalse(configuration.contains("api.example.test"));
    }
}
