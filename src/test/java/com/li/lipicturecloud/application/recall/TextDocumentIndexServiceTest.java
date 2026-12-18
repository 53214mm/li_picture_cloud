package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.document.DocumentFormat;
import com.li.lipicturecloud.infrastructure.document.TextBlock;
import com.li.lipicturecloud.infrastructure.document.TextDocument;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;

import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TextDocumentIndexServiceTest {
    static final Instant NOW = Instant.parse("2030-01-01T09:00:00Z");
    static final float[] VECTOR = {1, 0};
    @Autowired AssetRepository assets;
    final InMemoryRecallIndex index = new InMemoryRecallIndex();
    final RecallEmbedder embedder = mock(RecallEmbedder.class);
    TextDocumentSource source = asset -> new TextDocument(DocumentFormat.DOCX, List.of(
            new TextBlock(1, "h", 1, "现场记录"), new TextBlock(2, "p", 0, "上午检查"),
            new TextBlock(3, "p", 0, "完成青松七号校准"), new TextBlock(4, "h", 1, "结论"), new TextBlock(5, "p", 0, "一切正常")));
    TextDocumentIndexService service;
    long id;

    Asset state() { return assets.findById(id).orElseThrow(); }

    @BeforeEach void setUp() {
        id = assets.createTextDocumentPending(70, 5, 99, "W1.docx", NOW);
        assertThat(assets.claim(id, "t1", NOW, NOW.plusSeconds(300))).isTrue();
        when(embedder.embedAll(any())).thenAnswer(c -> Collections.nCopies(((List<?>) c.getArgument(0)).size(), VECTOR));
        service = new TextDocumentIndexService(assets, a -> source.load(a), embedder, index, Clock.fixed(NOW, ZoneOffset.UTC), d -> { });
    }

    @Test void sectionsAreIndexedByFirstBlockWithHeadingAndBecomeSearchable() {
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        var first = assets.findSegment(id, 2).orElseThrow();
        assertThat(first.understanding().text()).isEqualTo("上午检查\n\n完成青松七号校准");
        assertThat(first.understanding().summary()).isEqualTo("现场记录");
        assertThat(first.model()).isEqualTo(TextChunks.MODEL);
        assertThat(assets.findSegment(id, 5).orElseThrow().understanding().summary()).isEqualTo("结论");
        ArgumentCaptor<List<String>> texts = ArgumentCaptor.captor();
        verify(embedder).embedAll(texts.capture());
        assertThat(texts.getValue().getFirst()).startsWith("Word 文档《W1.docx》「现场记录」");
        assertThat(index.search(new RecallScope(99, List.of(5L)), VECTOR, Set.of(), 10)).hasSize(2);
    }

    @Test void neverDependsOnUnderstandingQuotaOrModelUsage() {
        assertThat(TextDocumentIndexService.class.getDeclaredFields()).noneMatch(f ->
                RecallQuota.class.isAssignableFrom(f.getType()) || ModelUsageService.class.isAssignableFrom(f.getType())
                        || UnderstandingModel.class.isAssignableFrom(f.getType()));
    }

    @Test void deletedOrMovedDocumentRequestsCleanup() {
        source = asset -> { throw new RecallImageSource.GoneException(); };      // 只有核实文档已删或换空间时才这样抛
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.DELETING);
    }

    @Test void unreadableBlocksAreRetriedThenFailWithAReasonAndCanBeRetriedByHand() {
        var good = source;
        source = asset -> { throw new IllegalStateException("blocks missing"); };
        service.process(id, "t1");                                                   // 第 1 次：稍后自动重试
        assertThat(state().status()).isEqualTo(AssetStatus.PENDING);
        assertThat(state().failCode()).isEqualTo("SOURCE_ERROR");
        for (String token : List.of("t2", "t3")) {
            assertThat(assets.claim(id, token, NOW.plusSeconds(3600), NOW.plusSeconds(3900))).isTrue();
            service.process(id, token);
        }
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);                   // 3 次用尽，失败且原因可见
        assertThat(state().failCode()).isEqualTo("SOURCE_ERROR");
        verifyNoInteractions(embedder);

        source = good;                                                                // 故障解除后由成员点重试
        assertThat(assets.resetFailed(id, NOW)).isTrue();
        assertThat(assets.claim(id, "t4", NOW, NOW.plusSeconds(300))).isTrue();
        service.process(id, "t4");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        assertThat(state().failCode()).isNull();
        assertThat(assets.findByDocumentId(70L)).map(Asset::id).contains(id);         // 同一条素材，没有重建
    }

    @Test void damagedContentThatCannotBeChunkedUsesBoundedSourceRetries() {
        var good = source;
        source = asset -> new TextDocument(DocumentFormat.TXT, List.of(
                new TextBlock(1, "p", 0, "字".repeat(TextChunks.MAX_STORED_CHARS + 1))));
        for (int attempt = 1; attempt <= 3; attempt++) {
            String token = "t" + attempt;
            if (attempt > 1) assertThat(assets.claim(id, token, NOW.plusSeconds(3600), NOW.plusSeconds(3900))).isTrue();
            service.process(id, token);
            assertThat(state().attempts()).isEqualTo(attempt);
            assertThat(state().status()).isEqualTo(attempt < 3 ? AssetStatus.PENDING : AssetStatus.FAILED);
            assertThat(state().failCode()).isEqualTo("SOURCE_ERROR");
        }
        assertThat(assets.findSegment(id, 1)).isEmpty();
        verifyNoInteractions(embedder);
        source = good;
        assertThat(assets.resetFailed(id, NOW)).isTrue();
        assertThat(assets.claim(id, "t4", NOW, NOW.plusSeconds(300))).isTrue();
        service.process(id, "t4");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        assertThat(state().failCode()).isNull();
    }

    @Test void documentDeletedWhileProcessingIsNotRevived() {
        var good = source;
        source = asset -> { assets.markDeletingByDocument(70L); return good.load(asset); };   // 读块列表期间用户删了文档
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.DELETING);
        assertThat(assets.findSegment(id, 2)).isEmpty();
        assertThat(index.search(new RecallScope(99, List.of(5L)), VECTOR, Set.of(), 10)).isEmpty();
    }

    @Test void headingOnlyContentFailsAsNoContent() {
        source = asset -> new TextDocument(DocumentFormat.MD, List.of(new TextBlock(1, "h", 1, "只有标题")));
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
    }

    @Test void permanentVectorFailureFailsWithoutAutomaticRetry() {
        doThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "bad", HttpHeaders.EMPTY, new byte[0], null))
                .when(embedder).embedAll(any());
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(assets.findSegment(id, 2)).isEmpty();
    }

    @Test void wrongTokenOrKindDoesNothing() {
        service.process(id, "other");
        assertThat(state().status()).isEqualTo(AssetStatus.PROCESSING);
        long pdf = assets.createDocumentPending(71, 5, 99, "a.pdf", NOW);
        assets.claim(pdf, "t2", NOW, NOW.plusSeconds(300));
        service.process(pdf, "t2");
        assertThat(assets.findById(pdf).orElseThrow().status()).isEqualTo(AssetStatus.PROCESSING);
        verifyNoInteractions(embedder);
    }
}
