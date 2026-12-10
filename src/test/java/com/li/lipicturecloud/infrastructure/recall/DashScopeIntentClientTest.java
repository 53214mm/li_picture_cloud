package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.IntentModel.Intent;
import com.li.lipicturecloud.application.recall.UnderstandingModel.RetryableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.net.URI;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DashScopeIntentClientTest {
    final ObjectMapper json = new ObjectMapper();
    final URI uri = URI.create("https://model.test/chat");
    final RestClient.Builder builder = RestClient.builder();
    final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    final DashScopeIntentClient client = new DashScopeIntentClient(
            new DashScopeChatCaller(builder.build(), json, uri, "test"), "qwen3.8-flash");

    @ParameterizedTest
    @CsvSource({"' One ',ONE","many,MANY","unsure,UNSURE","other,UNSURE"})
    void classifies(String mode, Intent expected) throws Exception {
        String content = json.writeValueAsString(Map.of("mode", mode));
        String response = json.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", content))),
                "usage", Map.of("prompt_tokens", 5, "completion_tokens", 3)));
        server.expect(requestTo(uri)).andExpect(request -> {
            var body = json.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
            assertThat(body.path("model").asText()).isEqualTo("qwen3.8-flash");
            assertThat(body.path("max_tokens").asInt()).isEqualTo(50);
            assertThat(body.at("/messages/0/content").asText()).isEqualTo(DashScopeIntentClient.INTENT_PROMPT.formatted("线索"));
        }).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        var result = client.classify("线索");
        assertThat(result.intent()).isEqualTo(expected);
        assertThat(result.inputTokens()).isEqualTo(5);
        assertThat(result.outputTokens()).isEqualTo(3);
        server.verify();
    }

    @Test void malformedReplyMeansUnsure() {
        server.expect(requestTo(uri)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertThat(client.classify("线索").intent()).isEqualTo(Intent.UNSURE);
    }

    @Test void httpFailureIsRetryable() {
        server.expect(requestTo(uri)).andRespond(withServerError());
        assertThatThrownBy(() -> client.classify("线索")).isInstanceOf(RetryableException.class).hasMessage("MODEL_5XX");
    }

    @Test void timeoutIsRetryable() {
        server.expect(requestTo(uri)).andRespond(withException(new java.net.SocketTimeoutException()));
        assertThatThrownBy(() -> client.classify("线索")).isInstanceOf(RetryableException.class).hasMessage("MODEL_UNAVAILABLE");
    }
}
