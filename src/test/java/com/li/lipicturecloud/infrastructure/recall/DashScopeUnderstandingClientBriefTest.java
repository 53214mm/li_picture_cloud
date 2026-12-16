package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.UnderstandingModel;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.*;

class DashScopeUnderstandingClientBriefTest {
    private static final String MODEL = "test-model";
    private final ObjectMapper json = new ObjectMapper();
    private final RecordingCaller caller = new RecordingCaller();
    private final UnderstandingModel client = new DashScopeUnderstandingClient(caller, MODEL);

    private class RecordingCaller extends DashScopeChatCaller {
        JsonNode parts;
        int maxTokens;
        JsonNode answer = json.createObjectNode();

        RecordingCaller() { super(null, null, null, null); }

        @Override Reply chat(String model, Object content, int limit, UnaryOperator<String> prepareModelJson) {
            assertThat(model).isEqualTo(MODEL);
            parts = json.valueToTree(content);
            maxTokens = limit;
            return new Reply(answer, 31, 17);
        }
    }

    @Test void sendsBriefPromptWith600Tokens() {
        for (int length : new int[]{1, 2, 3, 8193}) {
            byte[] jpeg = new byte[length];
            new java.util.Random(7).nextBytes(jpeg);
            client.understandBrief(jpeg);
            assertThat(caller.maxTokens).isEqualTo(600);
            assertThat(caller.parts.size()).isEqualTo(2);
            assertThat(caller.parts.at("/1/text").asText()).isEqualTo(DashScopeUnderstandingClient.BRIEF_PROMPT);
            String url = caller.parts.at("/0/image_url/url").asText();
            String prefix = "data:image/jpeg;base64,";
            assertThat(url).startsWith(prefix);
            assertThat(Base64.getDecoder().decode(url.substring(prefix.length()))).isEqualTo(jpeg);
        }
    }

    @Test void resultHasEmptyTextAndBriefVersion() {
        caller.answer = json.createObjectNode().put("text", "discarded").put("app", "IDE")
                .put("summary", "summary").put("visual", "blue").put("keywords", "a,b，c、d");
        var result = client.understandBrief(new byte[]{1});
        assertThat(result.promptVersion()).isEqualTo("brief-v2");
        assertThat(result.model()).isEqualTo(MODEL);
        assertThat(result.inputTokens()).isEqualTo(31);
        assertThat(result.outputTokens()).isEqualTo(17);
        assertThat(result.understanding().text()).isEmpty();
        assertThat(result.understanding().keywords()).containsExactly("a", "b", "c", "d");
        assertThat(result.understanding().app()).isEqualTo("IDE");
        assertThat(result.understanding().summary()).isEqualTo("summary");
        assertThat(result.understanding().visual()).isEqualTo("blue");
    }

    @Test void nonScreenshotAppIsEmpty() {
        var answer = json.createObjectNode().put("app", "");
        answer.putArray("keywords").add("photo");
        caller.answer = answer;
        var result = client.understandBrief(new byte[]{1});
        assertThat(result.understanding().app()).isEmpty();
        assertThat(result.understanding().keywords()).containsExactly("photo");
    }

    @Test void fullModeIsUnchanged() {
        var result = client.understand(new byte[]{1});
        assertThat(caller.parts.at("/1/text").asText()).isEqualTo(DashScopeUnderstandingClient.FULL_PROMPT);
        assertThat(result.promptVersion()).isEqualTo("full-v2");
        assertThat(caller.maxTokens).isEqualTo(4500);
    }
}
