package app.pforge.app.codex.security;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SensitiveDataRedactorTest {
    @Test
    public void removesExactSecretsKeysEndpointsAndHeaders() {
        String key = "sk" + "-example_abcdefghijklmnopqrstuvwxyz";
        String endpoint = "https://private.example.test/v1";
        String input = "POST " + endpoint + " Authorization: Bearer " + key
            + "\nx-api-key=" + key + "\nbody=" + key;

        String redacted = SensitiveDataRedactor.redact(input, key, endpoint);

        assertFalse(redacted.contains(key));
        assertFalse(redacted.contains(endpoint));
        assertTrue(redacted.contains("[REDACTED]"));
    }
}
