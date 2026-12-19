package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.JudgeModel.*;
import com.li.lipicturecloud.application.recall.UnderstandingModel.RetryableException;
import com.li.lipicturecloud.domain.recall.Understanding;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DashScopeJudgeClientTest {
    final DashScopeChatCaller caller = mock(DashScopeChatCaller.class);
    final DashScopeJudgeClient client = new DashScopeJudgeClient(caller, "flash");
    final List<Candidate> candidates = List.of(new Candidate(2,new Understanding("字".repeat(301),"IDE","红色","一行\n两行",List.of())),
            new Candidate(5,new Understanding("", "", "", "", List.of())));
    final String prompt = DashScopeJudgeClient.JUDGE_PROMPT.formatted("查", "",
            "[2] 软件：IDE｜画面：红色｜说明：一行 两行｜文字：" + "字".repeat(300) + "\n[5] 软件：｜画面：｜说明：｜文字：");

    void answer(Object value) {
        when(caller.chat("flash",prompt,1200)).thenReturn(new DashScopeChatCaller.Reply(new ObjectMapper().valueToTree(value),7,3));
    }

    private String submittedPrompt(List<Candidate> batch) {
        var reply = new DashScopeChatCaller.Reply(new ObjectMapper().valueToTree(Map.of("match", List.of())), 7, 3);
        when(caller.chat(eq("flash"), anyString(), eq(1200))).thenReturn(reply);
        client.judge("查", batch);
        var captured = ArgumentCaptor.forClass(String.class);
        verify(caller).chat(eq("flash"), captured.capture(), eq(1200));
        return captured.getValue();
    }

    @Test void imageOnlyJudgePromptIsUnchanged() {
        assertThat(DashScopeJudgeClient.PROMPT_VERSION).isEqualTo("judge-v1");
        assertThat(submittedPrompt(candidates))
                .contains("理由只能写候选信息里出现过的内容。\n只输出 JSON")
                .doesNotContain("PDF");
    }

    @Test void judgePromptExplainsDocumentPagesWhenAnyCandidateIsPdf() {
        var document = new Candidate(3, new Understanding("线索", "", "", "PDF 文档《甲.pdf》第 3 页", List.of()), true);
        assertThat(DashScopeJudgeClient.DOCUMENT_PROMPT_VERSION).isEqualTo("judge-v1-doc1");
        assertThat(submittedPrompt(List.of(candidates.getFirst(), document)))
                .containsSubsequence("理由只能写候选信息里出现过的内容。", DashScopeJudgeClient.DOCUMENT_HINT,
                        "只输出 JSON", "PDF 文档《甲.pdf》第 3 页");
    }

    @Test void selectsOnlyUniqueSuppliedIdsAndTruncatesAtCodePointBoundary() {
        String longReason = "𠮷".repeat(31);
        answer(Map.of("match",List.of(Map.of("id",1,"reason","越界"),Map.of("id",5,"reason","  "),
                Map.of("id","5","reason","格式错"),Map.of("id",5.9,"reason","格式错"),
                Map.of("id",2,"reason",longReason),Map.of("id",2,"reason","重复"))));
        var result = client.judge("查",candidates);
        assertThat(result.matches()).containsExactly(new Match(2,"𠮷".repeat(30)));
        assertThat(result.inputTokens()).isEqualTo(7);
        assertThat(result.outputTokens()).isEqualTo(3);
        verify(caller).chat("flash",prompt,1200);
    }

    @Test void acceptsLegacyNumberArrayWithoutReasons() {
        answer(Map.of("match", List.of(2,5,2,99)));
        assertThat(client.judge("查",candidates).matches()).containsExactly(new Match(2,""),new Match(5,""));
    }

    @Test void malformedMatchIsRetryable() {
        answer(Map.of("match","2"));
        assertThatThrownBy(() -> client.judge("查",candidates)).isInstanceOf(RetryableException.class).hasMessage("PARSE_ERROR");
    }
    @Test void textHintsOnlyAccompanyTextAndFollowPdfHints() {
        var u = new Understanding("正文", "", "", "说明", List.of());
        var text = new Candidate(1, u, true, true);
        var pdf = new Candidate(2, u, true);
        assertThat(submittedPrompt(List.of(text)))
                .contains(DashScopeJudgeClient.TEXT_HINT).doesNotContain(DashScopeJudgeClient.DOCUMENT_HINT);
        clearInvocations(caller);
        assertThat(submittedPrompt(List.of(text, pdf)))
                .containsSubsequence(DashScopeJudgeClient.DOCUMENT_HINT, DashScopeJudgeClient.TEXT_HINT);
    }
}
