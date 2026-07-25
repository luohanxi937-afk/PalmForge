package app.pforge.app.codex.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class ResponsesChatTranslatorTest {
    @Test
    public void translatesInstructionsToolCallsAndToolOutputs() throws Exception {
        JSONObject source = new JSONObject()
            .put("model", "gpt-test")
            .put("instructions", "Be concise")
            .put("input", new JSONArray()
                .put(new JSONObject()
                    .put("type", "message")
                    .put("role", "user")
                    .put("content", new JSONArray().put(new JSONObject()
                        .put("type", "input_text").put("text", "hello"))))
                .put(new JSONObject()
                    .put("type", "function_call")
                    .put("call_id", "call_1")
                    .put("name", "run_shell")
                    .put("arguments", "{\"command\":\"pwd\"}"))
                .put(new JSONObject()
                    .put("type", "function_call_output")
                    .put("call_id", "call_1")
                    .put("output", new JSONObject().put("stdout", "/tmp"))));

        JSONObject chat = ResponsesChatTranslator.toChatRequest(source);
        JSONArray messages = chat.getJSONArray("messages");
        assertEquals("system", messages.getJSONObject(0).getString("role"));
        assertEquals("user", messages.getJSONObject(1).getString("role"));
        assertEquals("assistant", messages.getJSONObject(2).getString("role"));
        assertEquals("run_shell", messages.getJSONObject(2)
            .getJSONArray("tool_calls").getJSONObject(0)
            .getJSONObject("function").getString("name"));
        assertEquals("tool", messages.getJSONObject(3).getString("role"));
        assertTrue(messages.getJSONObject(3).getString("content").contains("/tmp"));
    }

    @Test
    public void translatesChatCompletionToResponsesOutput() throws Exception {
        JSONObject chat = new JSONObject()
            .put("id", "chatcmpl-1")
            .put("created", 123L)
            .put("model", "gpt-test")
            .put("choices", new JSONArray().put(new JSONObject().put("message", new JSONObject()
                .put("content", "done")
                .put("tool_calls", new JSONArray().put(new JSONObject()
                    .put("id", "call_1")
                    .put("type", "function")
                    .put("function", new JSONObject()
                        .put("name", "run_shell")
                        .put("arguments", "{}")))))));

        JSONObject response = ResponsesChatTranslator.chatResponseToResponses(chat, "gpt-test");
        assertEquals("response", response.getString("object"));
        JSONArray output = response.getJSONArray("output");
        assertEquals("function_call", output.getJSONObject(0).getString("type"));
        assertEquals("message", output.getJSONObject(1).getString("type"));
        assertEquals("done", output.getJSONObject(1).getJSONArray("content")
            .getJSONObject(0).getString("text"));
    }

    @Test
    public void emitsUtf8ChatRequestBytes() throws Exception {
        byte[] result = ResponsesChatTranslator.toChatRequestBytes(
            "{\"model\":\"gpt-test\",\"input\":\"你好\"}"
                .getBytes(StandardCharsets.UTF_8));
        assertTrue(new String(result, StandardCharsets.UTF_8).contains("你好"));
    }
}
