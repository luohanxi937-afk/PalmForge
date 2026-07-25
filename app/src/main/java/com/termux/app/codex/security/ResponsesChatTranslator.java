package app.pforge.app.codex.security;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

public final class ResponsesChatTranslator {
    private ResponsesChatTranslator() {
    }

    public static byte[] toChatRequestBytes(byte[] responsesBody) throws Exception {
        JSONObject responses = new JSONObject(new String(responsesBody, StandardCharsets.UTF_8));
        return toChatRequest(responses).toString().getBytes(StandardCharsets.UTF_8);
    }

    public static JSONObject toChatRequest(JSONObject responses) throws Exception {
        JSONObject chat = new JSONObject();
        String model = stringValue(responses.opt("model"));
        if (!model.isEmpty()) chat.put("model", model);
        chat.put("messages", inputToMessages(responses.opt("input"), responses.opt("instructions")));

        copyNumber(responses, chat, "temperature");
        copyNumber(responses, chat, "top_p");
        if (responses.has("max_output_tokens") && !responses.isNull("max_output_tokens")) {
            chat.put("max_tokens", responses.opt("max_output_tokens"));
        }
        if (responses.has("stream") && !responses.isNull("stream")) {
            chat.put("stream", responses.optBoolean("stream", false));
        }
        if (responses.has("parallel_tool_calls") && !responses.isNull("parallel_tool_calls")) {
            chat.put("parallel_tool_calls", responses.opt("parallel_tool_calls"));
        }

        JSONArray tools = toolsToChat(responses.opt("tools"));
        if (tools != null && tools.length() > 0) chat.put("tools", tools);
        Object toolChoice = toolChoiceToChat(responses.opt("tool_choice"));
        if (toolChoice != null) chat.put("tool_choice", toolChoice);
        return chat;
    }

    public static JSONObject chatResponseToResponses(JSONObject chatResponse, String requestedModel)
        throws Exception {
        JSONObject response = new JSONObject();
        response.put("id", nonEmptyString(chatResponse.opt("id"), "resp_" + System.currentTimeMillis()));
        response.put("object", "response");
        response.put("created_at", numberValue(chatResponse.opt("created"), System.currentTimeMillis() / 1000L));
        response.put("status", "completed");
        response.put("model", nonEmptyString(chatResponse.opt("model"), requestedModel));

        JSONArray output = new JSONArray();
        JSONArray choices = chatResponse.optJSONArray("choices");
        if (choices != null) {
            for (int index = 0; index < choices.length(); index++) {
                JSONObject choice = choices.optJSONObject(index);
                if (choice == null) continue;
                JSONObject message = choice.optJSONObject("message");
                if (message == null) continue;
                appendReasoning(output, firstText(message, "reasoning_content", "reasoning"));
                appendToolCalls(output, message.optJSONArray("tool_calls"));
                String content = contentText(message.opt("content"));
                if (!content.isEmpty()) {
                    JSONObject item = new JSONObject();
                    item.put("type", "message");
                    item.put("role", "assistant");
                    item.put("content", new JSONArray().put(new JSONObject()
                        .put("type", "output_text")
                        .put("text", content)));
                    item.put("status", "completed");
                    output.put(item);
                }
            }
        }
        response.put("output", output);
        JSONObject usage = usageToResponses(chatResponse.optJSONObject("usage"));
        if (usage != null) response.put("usage", usage);
        return response;
    }

    private static JSONArray inputToMessages(Object input, Object instructions) throws Exception {
        JSONArray messages = new JSONArray();
        String instructionText = stringValue(instructions);
        if (!instructionText.isEmpty()) messages.put(message("system", instructionText));
        if (input instanceof String) {
            messages.put(message("user", (String) input));
            return messages;
        }
        if (!(input instanceof JSONArray)) return messages;

        String pendingReasoning = "";
        JSONArray inputItems = (JSONArray) input;
        for (int index = 0; index < inputItems.length(); index++) {
            JSONObject item = inputItems.optJSONObject(index);
            if (item == null) continue;
            String type = stringValue(item.opt("type"));
            if ("reasoning".equals(type)) {
                String reasoning = contentText(item.has("content") ? item.opt("content") : item.opt("summary"));
                if (!reasoning.isEmpty()) pendingReasoning = appendText(pendingReasoning, reasoning);
                continue;
            }
            if ("message".equals(type)) {
                String role = normalizeRole(stringValue(item.opt("role")));
                if (role.isEmpty()) continue;
                String content = contentText(item.opt("content"));
                if (content.isEmpty()) content = stringValue(item.opt("text"));
                if ("assistant".equals(role)) {
                    JSONObject last = lastMessage(messages);
                    if (last != null && "assistant".equals(last.optString("role"))
                        && !last.has("tool_calls")) {
                        last.put("content", appendText(last.optString("content", ""), content));
                        if (!pendingReasoning.isEmpty()) {
                            last.put("reasoning_content", appendText(
                                last.optString("reasoning_content", ""), pendingReasoning));
                        }
                    } else {
                        JSONObject assistant = message("assistant", content);
                        if (!pendingReasoning.isEmpty()) assistant.put("reasoning_content", pendingReasoning);
                        messages.put(assistant);
                    }
                    pendingReasoning = "";
                } else {
                    messages.put(message(role, content));
                }
                continue;
            }
            if ("function_call_output".equals(type) || "computer_call_output".equals(type)) {
                String callId = stringValue(item.opt("call_id"));
                if (callId.isEmpty()) continue;
                JSONObject tool = message("tool", stringify(item.opt("output")));
                tool.put("tool_call_id", callId);
                messages.put(tool);
                continue;
            }
            if ("function_call".equals(type)) {
                String callId = stringValue(item.opt("call_id"));
                if (callId.isEmpty()) callId = stringValue(item.opt("id"));
                String name = stringValue(item.opt("name"));
                if (callId.isEmpty() || name.isEmpty()) continue;
                JSONObject call = new JSONObject();
                call.put("id", callId);
                call.put("type", "function");
                call.put("function", new JSONObject()
                    .put("name", name)
                    .put("arguments", nonEmptyString(item.opt("arguments"), "{}")));
                JSONObject last = lastMessage(messages);
                if (last != null && "assistant".equals(last.optString("role"))
                    && !last.has("tool_call_id")) {
                    JSONArray calls = last.optJSONArray("tool_calls");
                    if (calls == null) {
                        calls = new JSONArray();
                        last.put("tool_calls", calls);
                    }
                    calls.put(call);
                    if (!pendingReasoning.isEmpty()) {
                        last.put("reasoning_content", appendText(
                            last.optString("reasoning_content", ""), pendingReasoning));
                    }
                } else {
                    JSONObject assistant = message("assistant", "");
                    assistant.put("tool_calls", new JSONArray().put(call));
                    if (!pendingReasoning.isEmpty()) assistant.put("reasoning_content", pendingReasoning);
                    messages.put(assistant);
                }
                pendingReasoning = "";
            }
        }
        return messages;
    }

    private static JSONArray toolsToChat(Object value) throws Exception {
        if (!(value instanceof JSONArray)) return null;
        JSONArray source = (JSONArray) value;
        JSONArray tools = new JSONArray();
        for (int index = 0; index < source.length(); index++) {
            JSONObject sourceTool = source.optJSONObject(index);
            if (sourceTool == null || !"function".equals(stringValue(sourceTool.opt("type")))) continue;
            JSONObject function = sourceTool.optJSONObject("function");
            if (function == null) function = sourceTool;
            String name = stringValue(function.opt("name"));
            if (name.isEmpty()) continue;
            JSONObject functionValue = new JSONObject().put("name", name);
            String description = stringValue(function.opt("description"));
            if (!description.isEmpty()) functionValue.put("description", description);
            if (function.has("parameters") && !function.isNull("parameters")) {
                functionValue.put("parameters", function.opt("parameters"));
            }
            tools.put(new JSONObject().put("type", "function").put("function", functionValue));
        }
        return tools;
    }

    private static Object toolChoiceToChat(Object value) throws Exception {
        if (value instanceof String) return value;
        if (!(value instanceof JSONObject)) return null;
        JSONObject source = (JSONObject) value;
        if (!"function".equals(stringValue(source.opt("type")))) return null;
        String name = stringValue(source.opt("name"));
        JSONObject function = source.optJSONObject("function");
        if (name.isEmpty() && function != null) name = stringValue(function.opt("name"));
        if (name.isEmpty()) return null;
        return new JSONObject().put("type", "function")
            .put("function", new JSONObject().put("name", name));
    }

    private static void appendReasoning(JSONArray output, String reasoning) throws Exception {
        if (reasoning.isEmpty()) return;
        output.put(new JSONObject()
            .put("type", "reasoning")
            .put("id", "rs_" + System.currentTimeMillis())
            .put("summary", new JSONArray())
            .put("content", new JSONArray().put(new JSONObject()
                .put("type", "reasoning_text")
                .put("text", reasoning))));
    }

    private static void appendToolCalls(JSONArray output, JSONArray calls) throws Exception {
        if (calls == null) return;
        for (int index = 0; index < calls.length(); index++) {
            JSONObject call = calls.optJSONObject(index);
            if (call == null) continue;
            JSONObject function = call.optJSONObject("function");
            if (function == null) continue;
            String name = stringValue(function.opt("name"));
            if (name.isEmpty()) continue;
            output.put(new JSONObject()
                .put("type", "function_call")
                .put("name", name)
                .put("call_id", nonEmptyString(call.opt("id"), "call_" + System.currentTimeMillis()))
                .put("arguments", nonEmptyString(function.opt("arguments"), "{}"))
                .put("status", "completed"));
        }
    }

    private static JSONObject usageToResponses(JSONObject usage) throws Exception {
        if (usage == null) return null;
        JSONObject result = new JSONObject();
        result.put("input_tokens", numberValue(usage.opt("prompt_tokens"), 0L));
        result.put("output_tokens", numberValue(usage.opt("completion_tokens"), 0L));
        result.put("total_tokens", numberValue(usage.opt("total_tokens"), 0L));
        return result;
    }

    private static JSONObject message(String role, String content) throws Exception {
        return new JSONObject().put("role", role).put("content", content == null ? "" : content);
    }

    private static JSONObject lastMessage(JSONArray messages) {
        return messages.length() == 0 ? null : messages.optJSONObject(messages.length() - 1);
    }

    private static void copyNumber(JSONObject source, JSONObject target, String key) throws Exception {
        if (source.has(key) && !source.isNull(key)) target.put(key, source.opt(key));
    }

    private static String normalizeRole(String role) {
        if ("developer".equals(role)) return "system";
        if ("system".equals(role) || "user".equals(role)
            || "assistant".equals(role) || "tool".equals(role)) return role;
        return "";
    }

    private static String contentText(Object value) {
        if (value instanceof String) return (String) value;
        if (!(value instanceof JSONArray)) return "";
        String result = "";
        JSONArray parts = (JSONArray) value;
        for (int index = 0; index < parts.length(); index++) {
            Object partValue = parts.opt(index);
            if (partValue instanceof String) result = appendText(result, (String) partValue);
            else if (partValue instanceof JSONObject) {
                JSONObject part = (JSONObject) partValue;
                String text = firstText(part, "text", "output_text", "input_text");
                if (!text.isEmpty()) result = appendText(result, text);
            }
        }
        return result;
    }

    private static String firstText(JSONObject value, String... keys) {
        for (String key : keys) {
            String text = stringValue(value.opt(key));
            if (!text.isEmpty()) return text;
        }
        return "";
    }

    private static String stringify(Object value) {
        if (value == null || value == JSONObject.NULL) return "";
        if (value instanceof String) return (String) value;
        return String.valueOf(value);
    }

    private static String stringValue(Object value) {
        if (value == null || value == JSONObject.NULL) return "";
        return value instanceof String ? (String) value : String.valueOf(value);
    }

    private static String nonEmptyString(Object value, String fallback) {
        String result = stringValue(value);
        return result.isEmpty() ? fallback : result;
    }

    private static long numberValue(Object value, long fallback) {
        if (value instanceof Number) return ((Number) value).longValue();
        try {
            return Long.parseLong(stringValue(value));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String appendText(String first, String second) {
        if (first == null || first.isEmpty()) return second == null ? "" : second;
        if (second == null || second.isEmpty()) return first;
        return first + "\n" + second;
    }
}
