package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.UnderstandingModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DashScopeUnderstandingClientTest {
    private final URI endpoint = URI.create("https://dashscope.test/chat");
    private final ObjectMapper json = new ObjectMapper();
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final DashScopeUnderstandingClient client = new DashScopeUnderstandingClient(
            new DashScopeChatCaller(builder.build(), json, endpoint, "test"), "qwen3.8-flash");

    private String response(String content) throws Exception {
        return json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",content))),
                "usage", Map.of("prompt_tokens",40,"completion_tokens",15)));
    }

    @Test void sendsExperimentRequestAndReadsFencedResultAndUsage() throws Exception {
        var content = json.writeValueAsString(Map.of("text","字","app","IDE","visual","深色","summary","图","keywords",List.of("云")));
        server.expect(requestTo(endpoint)).andExpect(header("Authorization","Bearer test"))
                .andExpect(jsonPath("$.model").value("qwen3.8-flash"))
                .andExpect(jsonPath("$.enable_thinking").value(false))
                .andExpect(jsonPath("$.temperature").value(0.1))
                .andExpect(jsonPath("$.max_tokens").value(4500))
                .andExpect(jsonPath("$.messages[0].content[0].image_url.url").value("data:image/jpeg;base64,AQ=="))
                .andExpect(jsonPath("$.messages[0].content[1].text").value(DashScopeUnderstandingClient.FULL_PROMPT))
                .andRespond(withSuccess(response("```json\n"+content+"\n```"), MediaType.APPLICATION_JSON));
        var result = client.understand(new byte[]{1});
        assertThat(result.understanding()).isEqualTo(new com.li.lipicturecloud.domain.recall.Understanding(
                "字","IDE","深色","图",List.of("云")));
        assertThat(result.inputTokens()).isEqualTo(40);
        assertThat(result.outputTokens()).isEqualTo(15);
    }

    @Test void splitsKeywordsReturnedAsText() throws Exception {
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response("{\"keywords\":\"云、图,字\"}"),MediaType.APPLICATION_JSON));
        assertThat(client.understand(new byte[]{1}).understanding().keywords()).containsExactly("云","图","字");
    }

    @Test void invalidContentCanBeRetried() throws Exception {
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response("invalid"),MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.understand(new byte[]{1})).isInstanceOf(UnderstandingModel.RetryableException.class)
                .hasMessage("PARSE_ERROR");
    }

    @ParameterizedTest @CsvSource({"429,RATE_LIMITED","500,MODEL_5XX","401,MODEL_REJECTED"})
    void classifiesHttpErrors(int status,String code) {
        server.expect(requestTo(endpoint)).andRespond(withStatus(HttpStatus.valueOf(status)));
        assertThatThrownBy(() -> client.understand(new byte[]{1}))
                .isInstanceOf(status == 401 ? IllegalStateException.class : UnderstandingModel.RetryableException.class)
                .hasMessage(code);
    }
}
