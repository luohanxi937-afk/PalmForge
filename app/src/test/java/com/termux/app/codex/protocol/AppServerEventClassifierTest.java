package app.pforge.app.codex.protocol;

import org.junit.Assert;
import org.junit.Test;

import java.util.Set;

public class AppServerEventClassifierTest {

    @Test
    public void emptyInputIsNotAnError() {
        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify("  ");

        Assert.assertFalse(result.isError());
        Assert.assertEquals(AppServerEventClassifier.Category.NONE, result.getPrimaryCategory());
        Assert.assertEquals("", result.getMessage());
    }

    @Test
    public void nonErrorEventDoesNotClassifyPayloadText() {
        String event = "{\"method\":\"item/agentMessage/delta\",\"params\":{"
            + "\"delta\":\"401 Unauthorized. Reconnecting... 1/5\"}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertFalse(result.isError());
        Assert.assertFalse(result.willRetry());
        Assert.assertEquals(AppServerEventClassifier.Category.NONE, result.getPrimaryCategory());
    }

    @Test
    public void classifiesJsonRpcAuthenticationErrorAndRedactsKey() {
        String event = "{\"id\":7,\"error\":{"
            + "\"code\":401,\"message\":\"Incorrect API key provided: sk-live-secret-value\"}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertEquals(AppServerEventClassifier.Category.AUTH, result.getPrimaryCategory());
        Assert.assertTrue(result.hasCategory(AppServerEventClassifier.Category.AUTH));
        Assert.assertTrue(result.getMessage().contains("[REDACTED]"));
        Assert.assertFalse(result.getMessage().contains("sk-live-secret-value"));
        Assert.assertFalse(result.getMessage().startsWith("{"));
    }

    @Test
    public void classifiesAuthenticationFromCodexErrorInfo() {
        String event = "{\"method\":\"error\",\"params\":{"
            + "\"error\":{\"codexErrorInfo\":\"unauthorized\"},\"willRetry\":false}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertEquals(AppServerEventClassifier.Category.AUTH, result.getPrimaryCategory());
        Assert.assertEquals(
            "Authentication failed. Check the API key and authentication settings.",
            result.getMessage()
        );
    }

    @Test
    public void classifiesCamelCaseTransportError() {
        String event = "{\"method\":\"error\",\"params\":{\"error\":{"
            + "\"message\":\"Stream disconnected before completion\","
            + "\"codexErrorInfo\":{\"responseStreamDisconnected\":{\"httpStatusCode\":502}}}}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertEquals(AppServerEventClassifier.Category.TRANSPORT, result.getPrimaryCategory());
        Assert.assertEquals("Stream disconnected before completion", result.getMessage());
    }

    @Test
    public void classifiesSnakeCaseTransportError() {
        String event = "{\"error\":{\"message\":\"upstream failed\","
            + "\"codex_error_info\":{\"http_connection_failed\":{\"http_status_code\":502}}}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertEquals(AppServerEventClassifier.Category.TRANSPORT, result.getPrimaryCategory());
        Assert.assertEquals("upstream failed", result.getMessage());
    }

    @Test
    public void classifiesTurnStateMismatch() {
        String event = "{\"id\":8,\"error\":{\"code\":-32602,"
            + "\"message\":\"expected active turn id turn-2, got turn-1\"}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertEquals(AppServerEventClassifier.Category.TURN_STATE, result.getPrimaryCategory());
        Assert.assertTrue(result.hasCategory(AppServerEventClassifier.Category.TURN_STATE));
    }

    @Test
    public void retryIsOrthogonalToUnderlyingTransportFailure() {
        String event = "{\"method\":\"error\",\"params\":{\"willRetry\":true,\"error\":{"
            + "\"message\":\"connection reset by peer\"}}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertEquals(AppServerEventClassifier.Category.TRANSPORT, result.getPrimaryCategory());
        Assert.assertTrue(result.hasCategory(AppServerEventClassifier.Category.TRANSPORT));
        Assert.assertTrue(result.hasCategory(AppServerEventClassifier.Category.RETRY));
        Assert.assertTrue(result.willRetry());
    }

    @Test
    public void extractsRetryProgress() {
        String event = "{\"method\":\"error\",\"params\":{\"willRetry\":true,\"error\":{"
            + "\"message\":\"Reconnecting... 2 / 5\"}}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertTrue(result.hasCategory(AppServerEventClassifier.Category.RETRY));
        Assert.assertEquals(2, result.getRetryAttempt());
        Assert.assertEquals(5, result.getRetryLimit());
    }

    @Test
    public void falseRetryFlagDoesNotClassifyAsRetry() {
        String event = "{\"method\":\"error\",\"params\":{\"willRetry\":false,"
            + "\"error\":{\"message\":\"model does not exist\"}}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertFalse(result.willRetry());
        Assert.assertEquals(AppServerEventClassifier.Category.UNKNOWN, result.getPrimaryCategory());
    }

    @Test
    public void extractsFailedTurnMessage() {
        String event = "{\"method\":\"turn/completed\",\"params\":{\"threadId\":\"thread-1\","
            + "\"turn\":{\"id\":\"turn-1\",\"status\":\"failed\",\"items\":[],"
            + "\"error\":{\"message\":\"Model overloaded\",\"codexErrorInfo\":\"serverOverloaded\"}}}}";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(event);

        Assert.assertTrue(result.isError());
        Assert.assertEquals(AppServerEventClassifier.Category.UNKNOWN, result.getPrimaryCategory());
        Assert.assertEquals("Model overloaded", result.getMessage());
    }

    @Test
    public void extractsDeepestProviderMessage() {
        String event = "{\"id\":9,\"error\":{\"message\":\"request failed\",\"data\":{"
            + "\"error\":{\"message\":\"Provider unavailable\"}}}}";

        Assert.assertEquals(
            "Provider unavailable",
            AppServerEventClassifier.extractErrorMessage(event)
        );
    }

    @Test
    public void decodesJsonEscapesAndCollapsesWhitespace() {
        String event = "{\"error\":{\"message\":\"Line one\\nLine two \\u4f60\\u597d\"}}";

        Assert.assertEquals(
            "Line one Line two \u4f60\u597d",
            AppServerEventClassifier.extractErrorMessage(event)
        );
    }

    @Test
    public void unwrapsJsonStoredInsideMessage() {
        String event = "{\"error\":{\"message\":"
            + "\"{\\\"error\\\":{\\\"message\\\":\\\"Useful provider message\\\"}}\"}}";

        Assert.assertEquals(
            "Useful provider message",
            AppServerEventClassifier.extractErrorMessage(event)
        );
    }

    @Test
    public void malformedJsonReturnsSafeFallback() {
        String malformed = "{\"error\":{\"message\":\"private provider payload\"";

        AppServerEventClassifier.Classification result = AppServerEventClassifier.classify(malformed);

        Assert.assertEquals(AppServerEventClassifier.Category.UNKNOWN, result.getPrimaryCategory());
        Assert.assertFalse(result.getMessage().contains("private provider payload"));
        Assert.assertFalse(result.getMessage().contains("{\"error\""));
    }

    @Test
    public void unknownJsonErrorDoesNotExposeWholeEvent() {
        String event = "{\"id\":4,\"error\":{\"code\":-32603,"
            + "\"data\":{\"trace\":[\"private-line-one\",\"private-line-two\"]}}}";

        String message = AppServerEventClassifier.extractErrorMessage(event);

        Assert.assertEquals("The request failed without a safe error message.", message);
        Assert.assertFalse(message.contains("trace"));
        Assert.assertFalse(message.contains("private-line-one"));
        Assert.assertFalse(message.startsWith("{"));
    }

    @Test
    public void redactsBearerJwtAndCredentialAssignments() {
        String event = "{\"error\":{\"message\":"
            + "\"Authorization: Bearer abcdefghijklmnop; "
            + "api_key=family-secret; "
            + "token eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signaturevalue\"}}";

        String message = AppServerEventClassifier.extractErrorMessage(event);

        Assert.assertFalse(message.contains("abcdefghijklmnop"));
        Assert.assertFalse(message.contains("family-secret"));
        Assert.assertFalse(message.contains("eyJhbGciOiJIUzI1NiJ9"));
    }

    @Test
    public void returnedCategorySetIsImmutable() {
        Set<AppServerEventClassifier.Category> categories = AppServerEventClassifier
            .classify("connection reset; retrying")
            .getCategories();

        try {
            categories.add(AppServerEventClassifier.Category.AUTH);
            Assert.fail("Expected an immutable category set");
        } catch (UnsupportedOperationException expected) {
            Assert.assertTrue(categories.contains(AppServerEventClassifier.Category.TRANSPORT));
            Assert.assertTrue(categories.contains(AppServerEventClassifier.Category.RETRY));
        }
    }

    @Test
    public void displayMessageHasABoundedLength() {
        StringBuilder message = new StringBuilder();
        for (int index = 0; index < 500; index++) message.append('x');

        String result = AppServerEventClassifier.extractErrorMessage(message.toString());

        Assert.assertEquals(320, result.length());
        Assert.assertTrue(result.endsWith("..."));
    }
}
