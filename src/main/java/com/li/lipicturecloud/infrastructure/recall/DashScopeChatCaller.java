package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.UnderstandingModel.RetryableException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

public class DashScopeChatCaller {
    public record Reply(JsonNode content, long inputTokens, long outputTokens) {}

    private final RestClient rest;
    private final ObjectMapper json;
    private final URI endpoint;
    private final String key;

    public DashScopeChatCaller(RestClient rest, ObjectMapper json, URI endpoint, String key) {
        this.rest = rest;
        this.json = json;
        this.endpoint = endpoint;
        this.key = key;
    }

    public static DashScopeChatCaller production(ObjectMapper json, URI endpoint, String key, Duration timeout) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        return new DashScopeChatCaller(RestClient.builder().requestFactory(factory).build(), json, endpoint, key);
    }

    public Reply chat(String model, Object content, int maxTokens) {
        return chat(model, content, maxTokens, UnaryOperator.identity());
    }

    Reply chat(String model, Object content, int maxTokens, UnaryOperator<String> prepareModelJson) {
        String body;
        try {
            body = rest.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                    .body(Map.of("model",model, "enable_thinking",false, "temperature",0.1, "max_tokens",maxTokens,
                            "messages",List.of(Map.of("role","user","content",content))))
                    .retrieve().onStatus(s -> s.isError(), (req,res) -> {
                        int status = res.getStatusCode().value();
                        if (status == 429) throw new RetryableException("RATE_LIMITED");
                        if (status >= 500) throw new RetryableException("MODEL_5XX");
                        throw new IllegalStateException("MODEL_REJECTED");
                    }).body(String.class);
        } catch (ResourceAccessException e) {
            throw new RetryableException("MODEL_UNAVAILABLE");
        }
        if (body == null) throw new RetryableException("PARSE_ERROR");
        long outputTokens = -1;
        try {
            JsonNode root = json.readTree(body);
            var usage = root.path("usage");
            outputTokens = usage.path("completion_tokens").asLong(-1);
            String text = root.path("choices").path(0).path("message").path("content").asText("");
            int start = text.indexOf('{'), end = text.lastIndexOf('}');
            if (start < 0 || end < start) throw new RetryableException("PARSE_ERROR", outputTokens);
            return new Reply(json.readTree(prepareModelJson.apply(text.substring(start,end+1))),usage.path("prompt_tokens").asLong(),
                    usage.path("completion_tokens").asLong());
        } catch (JsonProcessingException e) {
            throw new RetryableException("PARSE_ERROR", outputTokens);
        }
    }
}
