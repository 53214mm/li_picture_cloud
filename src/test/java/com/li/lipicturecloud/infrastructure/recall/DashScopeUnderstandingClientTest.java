package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.RecallDocuments;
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
    private static final String EXPECTED_PROMPT = """
            这是一张用户上传的图片，可能是电脑或手机截图，也可能是照片、插画、设计稿或其他图像。只输出一个 JSON 对象，不要输出任何其他内容。字段：
            text：图中能看清的全部文字，大致按从上到下的顺序原样抄写；重复的菜单、按钮可以省略；最多 1500 字。
            app：截图里是什么软件或网站，例如 IntelliJ IDEA、Chrome 里的 GitHub、微信、DataGrip、终端。不是截图的图片（照片、插画、设计稿、海报等）写空字符串。
            visual：画面特征，例如深色还是浅色背景、主要颜色、有没有弹窗、红色报错、图表、照片、插画、二维码等。
            summary：用一句中文说明这张图是什么、展示了什么；不是截图就不要称为截图。
            keywords：5 到 10 个便于检索的关键词，中英文都可以。""";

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
                .andExpect(jsonPath("$.messages[0].content[1].text").value(EXPECTED_PROMPT))
                .andRespond(withSuccess(response("```json\n"+content+"\n```"), MediaType.APPLICATION_JSON));
        var result = client.understand(new byte[]{1});
        assertThat(result.understanding()).isEqualTo(new com.li.lipicturecloud.domain.recall.Understanding(
                "字","IDE","深色","图",List.of("云")));
        assertThat(result.inputTokens()).isEqualTo(40);
        assertThat(result.outputTokens()).isEqualTo(15);
    }

    @Test void acceptsAnIllustrationWithNoSoftwareName() throws Exception {
        var content = json.writeValueAsString(Map.of("summary", "说明", "app", "", "visual", "蓝天"));
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response(content), MediaType.APPLICATION_JSON));
        var result = client.understand(new byte[]{1});
        assertThat(result.understanding().app()).isEmpty();
        assertThat(RecallDocuments.describe(result.understanding())).isEqualTo("说明\n软件：\n画面：蓝天\n关键词：");
        assertThat(result.promptVersion()).isEqualTo("full-v2");
    }

    @Test void splitsKeywordsReturnedAsText() throws Exception {
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response("{\"keywords\":\"云、图,字\"}"),MediaType.APPLICATION_JSON));
        assertThat(client.understand(new byte[]{1}).understanding().keywords()).containsExactly("云","图","字");
    }

    @Test void pdfPagePreservesRawLineBreaksInQuotedText() throws Exception {
        String text = "第一行\r\n引号\"与反斜杠\\\n最后一行";
        String content = "{\n  \"text\": " + json.writeValueAsString(text)
                .replace("\\r", "\r").replace("\\n", "\n") + "\n}";
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response(content), MediaType.APPLICATION_JSON));
        var result = client.understandPdfPage(new byte[]{1});
        assertThat(result.understanding().text()).isEqualTo(text);
        assertThat(result.outputTokens()).isEqualTo(15);
        server.verify();
    }

    @Test void pdfPageRecognizesEscapeIntroducerFollowedByActualLineEnding() throws Exception {
        String content = "{\"text\":\"一\\\n二\\\r\n三\\\r四\"}";
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response(content), MediaType.APPLICATION_JSON));
        assertThat(client.understandPdfPage(new byte[]{1}).understanding().text()).isEqualTo("一\n二\r\n三\r四");
    }

    @Test void imageStillRejectsRawNewlineInsideString() throws Exception {
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response("{\"text\":\"一\n二\"}"), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.understand(new byte[]{1})).hasMessage("PARSE_ERROR");
    }

    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "{\"text\":\"一\t二\"}", "{\"text\":\"一\n二\",}", "{\"text\":\"\\q\"}" })
    @ParameterizedTest void pdfPageStillRejectsOtherMalformedJson(String content) throws Exception {
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response(content), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.understandPdfPage(new byte[]{1})).hasMessage("PARSE_ERROR");
    }

    @Test void parseErrorRetainsReportedOutputTokens() throws Exception {
        server.expect(requestTo(endpoint)).andRespond(withSuccess(response("{"),MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.understand(new byte[]{1}))
                .isInstanceOfSatisfying(UnderstandingModel.RetryableException.class, e -> {
                    assertThat(e.code()).isEqualTo("PARSE_ERROR");
                    assertThat(e.outputTokens()).isEqualTo(15);
                });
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
