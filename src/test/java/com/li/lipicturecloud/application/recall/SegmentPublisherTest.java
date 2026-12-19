package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SegmentPublisherTest {
    static final Instant NOW = Instant.parse("2030-01-01T09:00:00Z");
    @Autowired AssetRepository assets;

    @Test void descriptionsAndTextsAreEmbeddedInDraftOrderThenPublished() {
        long id = assets.createDocumentPending(8, 5, 99, "a.pdf", NOW);
        assertThat(assets.claim(id, "t1", NOW, NOW.plusSeconds(300))).isTrue();
        RecallEmbedder embedder = mock(RecallEmbedder.class);
        when(embedder.embedAll(any())).thenAnswer(c -> Collections.nCopies(((List<?>) c.getArgument(0)).size(), new float[]{1, 0}));
        var index = new InMemoryRecallIndex();
        var publisher = new SegmentPublisher(assets, embedder, index, Clock.fixed(NOW, ZoneOffset.UTC), d -> { }, "pdf");
        var drafts = List.of(
                new AssetRepository.SegmentDraft(1, new Understanding("甲", "", "", "", List.of()), "m", "v"),
                new AssetRepository.SegmentDraft(2, new Understanding("乙", "", "", "", List.of()), "m", "v"));

        assertThat(publisher.publish(assets.findById(id).orElseThrow(), "t1", drafts, List.of("说明一", "说明二"))).isTrue();

        ArgumentCaptor<List<String>> texts = ArgumentCaptor.captor();
        verify(embedder).embedAll(texts.capture());
        assertThat(texts.getValue()).containsExactly("说明一", "甲", "说明二", "乙");
        assertThat(assets.findById(id).orElseThrow().status()).isEqualTo(AssetStatus.READY);
        assertThat(index.search(new RecallScope(99, List.of(5L)), new float[]{1, 0}, java.util.Set.of(), 10)).hasSize(2);
    }
}
