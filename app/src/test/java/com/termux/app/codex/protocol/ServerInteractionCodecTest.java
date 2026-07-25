package app.pforge.app.codex.protocol;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class ServerInteractionCodecTest {
    @Test
    public void numericAndStringRequestIdsHaveDistinctKeys() {
        Assert.assertNotEquals(
            ServerInteractionCodec.requestKey(4, 42L),
            ServerInteractionCodec.requestKey(4, "42"));
    }

    @Test
    public void defaultAnswersChooseFirstOptionAndKeepFreeTextEmpty() throws Exception {
        JSONObject params = new JSONObject();
        JSONArray questions = new JSONArray();
        questions.put(question("choice", "继续", "停止"));
        JSONObject freeText = new JSONObject();
        freeText.put("id", "details");
        freeText.put("question", "补充说明");
        questions.put(freeText);
        params.put("questions", questions);

        JSONObject answers = ServerInteractionCodec.defaultUserInputAnswers(params);

        Assert.assertEquals("继续",
            answers.getJSONObject("choice").getJSONArray("answers").getString(0));
        Assert.assertEquals(0,
            answers.getJSONObject("details").getJSONArray("answers").length());
    }

    @Test
    public void responsePreservesStringRequestIdAndAnswerShape() throws Exception {
        JSONObject answers = new JSONObject();
        JSONObject selected = new JSONObject();
        selected.put("answers", new JSONArray().put("继续"));
        answers.put("choice", selected);

        JSONObject response = ServerInteractionCodec.userInputResponse("request-42", answers);

        Assert.assertEquals("request-42", response.get("id"));
        Assert.assertEquals("继续", response.getJSONObject("result")
            .getJSONObject("answers").getJSONObject("choice")
            .getJSONArray("answers").getString(0));
    }

    private JSONObject question(String id, String... labels) throws Exception {
        JSONObject question = new JSONObject();
        question.put("id", id);
        question.put("question", "请选择");
        JSONArray options = new JSONArray();
        for (String label : labels) {
            JSONObject option = new JSONObject();
            option.put("label", label);
            option.put("description", "");
            options.put(option);
        }
        question.put("options", options);
        return question;
    }
}
