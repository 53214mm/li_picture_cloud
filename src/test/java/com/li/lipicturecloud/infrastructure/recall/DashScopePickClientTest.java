package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.PickModel;
import com.li.lipicturecloud.domain.recall.Understanding;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DashScopePickClientTest {
    final ObjectMapper json=new ObjectMapper();
    final URI uri=URI.create("https://model.test/chat");
    final RestClient.Builder builder=RestClient.builder();
    final MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
    final DashScopePickClient client=new DashScopePickClient(new DashScopeChatCaller(builder.build(),json,uri,"test"),"flash");
    String response(List<?> picks,String note) throws Exception {
        String content=json.writeValueAsString(Map.of("picks",picks,"note",note));
        return json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",content)))));
    }

    private String promptOf(ClientHttpRequest request) throws IOException {
        var mock = (MockClientHttpRequest) request;
        return json.readTree(mock.getBodyAsBytes()).path("messages").get(0).path("content").asText();
    }

    @Test void submitsNumberedCandidatesAndKeepsOnlyThreeUniqueValidPicks() throws Exception {
        var raw=List.of(9,2,2,1,3,4).stream().map(id->Map.of("id",id,"reason","蓝色")).toList();
        var candidates=IntStream.rangeClosed(1,4).mapToObj(i->new PickModel.Candidate(i,Instant.EPOCH,
                new Understanding("字".repeat(401),"IDE","红色","屏幕",List.of()))).toList();
        server.expect(requestTo(uri)).andExpect(req -> {
            String prompt = promptOf(req);
            assertThat(prompt).contains("理由和 note 只能写候选信息里出现过的内容；「软件」为空的候选不是截图，不要称为截图或说它来自某个软件。");
            assertThat(prompt).contains("最多 3 张","线索","[1] 1970-01-01T08:00:00｜软件：IDE","字".repeat(400)).doesNotContain("字".repeat(401));
        }).andRespond(withSuccess(response(raw,"说明"),MediaType.APPLICATION_JSON));
        assertThat(client.pick("线索",candidates).picks()).extracting(PickModel.Pick::number).containsExactly(2,1,3);
    }
    @Test void identifiesTheRevisedPickPrompt() {
        assertThat(DashScopePickClient.PROMPT_VERSION).isEqualTo("pick-v2");
        assertThat(DashScopePickClient.DOCUMENT_PROMPT_VERSION).isEqualTo("pick-v2-doc1");
    }

    @Test void imageOnlyPromptIsUnchanged() throws Exception {
        var candidates = List.of(new PickModel.Candidate(1, Instant.EPOCH,
                new Understanding("字", "IDE", "红色", "屏幕", List.of())));
        server.expect(requestTo(uri)).andExpect(req -> {
            assertThat(promptOf(req))
                    .contains("如果没有一张真正符合，就返回空列表，并在 note 里直说没找到，不要硬凑。\n只输出 JSON")
                    .doesNotContain("PDF");
        }).andRespond(withSuccess(response(List.of(), "没找到"), MediaType.APPLICATION_JSON));
        client.pick("线索", candidates);
        server.verify();
    }

    @Test void promptExplainsDocumentPagesWhenAnyCandidateIsPdf() throws Exception {
        var candidates = List.of(
                new PickModel.Candidate(1, Instant.EPOCH, new Understanding("字", "IDE", "红色", "屏幕", List.of())),
                new PickModel.Candidate(2, Instant.EPOCH,
                        new Understanding("海盐浮标", "", "", "PDF 文档《甲.pdf》第 3 页", List.of()), true));
        server.expect(requestTo(uri)).andExpect(req -> {
            String prompt = promptOf(req);
            assertThat(prompt).containsSubsequence("不要硬凑。", DashScopePickClient.DOCUMENT_HINT, "只输出 JSON",
                    "PDF 文档《甲.pdf》第 3 页");
        }).andRespond(withSuccess(response(List.of(), "没有找到相符的内容"), MediaType.APPLICATION_JSON));
        client.pick("线索", candidates);
        server.verify();
    }

    @Test void retainsEmptyListAndNote() throws Exception {
        server.expect(requestTo(uri)).andRespond(withSuccess(response(List.of(),"没有找到"),MediaType.APPLICATION_JSON));
        var r=client.pick("猫",List.of());assertThat(r.picks()).isEmpty();assertThat(r.note()).isEqualTo("没有找到");
    }
    @Test void textHintsOnlyAccompanyTextAndFollowPdfHints() throws Exception {
        var u = new Understanding("正文", "", "", "说明", List.of());
        var text = new PickModel.Candidate(1, Instant.EPOCH, u, true, true);
        var pdf = new PickModel.Candidate(2, Instant.EPOCH, u, true);
        server.expect(requestTo(uri)).andExpect(req -> assertThat(promptOf(req))
                .contains(DashScopePickClient.TEXT_HINT).doesNotContain(DashScopePickClient.DOCUMENT_HINT))
                .andRespond(withSuccess(response(List.of(), ""), MediaType.APPLICATION_JSON));
        server.expect(requestTo(uri)).andExpect(req -> assertThat(promptOf(req))
                .containsSubsequence(DashScopePickClient.DOCUMENT_HINT, DashScopePickClient.TEXT_HINT))
                .andRespond(withSuccess(response(List.of(), ""), MediaType.APPLICATION_JSON));
        client.pick("线索", List.of(text));
        client.pick("线索", List.of(text, pdf));
        server.verify();
    }
}
