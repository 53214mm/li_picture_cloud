package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.PickModel;
import com.li.lipicturecloud.domain.recall.Understanding;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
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
    @Test void submitsNumberedCandidatesAndKeepsOnlyThreeUniqueValidPicks() throws Exception {
        var raw=List.of(9,2,2,1,3,4).stream().map(id->Map.of("id",id,"reason","蓝色")).toList();
        var candidates=IntStream.rangeClosed(1,4).mapToObj(i->new PickModel.Candidate(i,Instant.EPOCH,
                new Understanding("字".repeat(401),"IDE","红色","屏幕",List.of()))).toList();
        server.expect(requestTo(uri)).andExpect(req -> {
            var mock=(org.springframework.mock.http.client.MockClientHttpRequest)req;
            String prompt=json.readTree(mock.getBodyAsBytes()).path("messages").get(0).path("content").asText();
            assertThat(prompt).contains("理由和 note 只能写候选信息里出现过的内容；「软件」为空的候选不是截图，不要称为截图或说它来自某个软件。");
            assertThat(prompt).contains("最多 3 张","线索","[1] 1970-01-01T08:00:00｜软件：IDE","字".repeat(400)).doesNotContain("字".repeat(401));
        }).andRespond(withSuccess(response(raw,"说明"),MediaType.APPLICATION_JSON));
        assertThat(client.pick("线索",candidates).picks()).extracting(PickModel.Pick::number).containsExactly(2,1,3);
    }
    @Test void identifiesTheRevisedPickPrompt() {
        assertThat(DashScopePickClient.PROMPT_VERSION).isEqualTo("pick-v2");
    }

    @Test void retainsEmptyListAndNote() throws Exception {
        server.expect(requestTo(uri)).andRespond(withSuccess(response(List.of(),"没有找到"),MediaType.APPLICATION_JSON));
        var r=client.pick("猫",List.of());assertThat(r.picks()).isEmpty();assertThat(r.note()).isEqualTo("没有找到");
    }
}
