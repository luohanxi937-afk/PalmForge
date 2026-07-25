package app.pforge.app.codex.protocol;

import org.json.JSONArray;
import org.json.JSONObject;

public final class ServerInteractionCodec {
    private ServerInteractionCodec() {}

    public static String requestKey(int generation, Object requestId) {
        String type = requestId instanceof Number ? "number"
            : requestId instanceof String ? "string" : "other";
        return generation + ":" + type + ":"
            + (requestId == null ? "null" : String.valueOf(requestId));
    }

    public static JSONObject defaultUserInputAnswers(JSONObject params) {
        JSONObject answers = new JSONObject();
        JSONArray questions = params == null ? null : params.optJSONArray("questions");
        if (questions == null) return answers;
        for (int index = 0; index < questions.length(); index++) {
            JSONObject question = questions.optJSONObject(index);
            if (question == null) continue;
            String questionId = question.optString("id", "");
            if (questionId.isEmpty()) continue;
            JSONArray values = new JSONArray();
            JSONArray options = question.optJSONArray("options");
            if (options != null && options.length() > 0) {
                JSONObject first = options.optJSONObject(0);
                String label = first == null ? "" : first.optString("label", "");
                if (!label.isEmpty()) values.put(label);
            }
            try {
                JSONObject answer = new JSONObject();
                answer.put("answers", values);
                answers.put(questionId, answer);
            } catch (Exception ignored) {
            }
        }
        return answers;
    }

    public static JSONObject userInputResponse(Object requestId, JSONObject answers) throws Exception {
        JSONObject response = new JSONObject();
        response.put("id", requestId);
        JSONObject result = new JSONObject();
        result.put("answers", answers == null ? new JSONObject() : answers);
        response.put("result", result);
        return response;
    }
}
