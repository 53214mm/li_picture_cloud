package com.li.lipicturecloud.domain.companion;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CompanionChatEpisodeTest {

    private static final Instant START = Instant.parse("2026-11-29T02:00:00Z");
    private static final Instant END = Instant.parse("2026-11-29T02:30:00Z");

    private static CompanionChatEpisode episode(Long id, long companionId, long subjectId, long first, long last,
                                                Instant started, Instant ended, String summary,
                                                String provider, String model) {
        return new CompanionChatEpisode(id, companionId, subjectId, first, last, started, ended, summary,
                provider, model, END);
    }

    @Test
    void stripsSummaryAndOnlyNonEmptySummaryIsMemorable() {
        CompanionChatEpisode remembered = episode(null, 1, 2, 10, 20, START, END, "  聊了旅行计划  ", "dashscope", "qwen");
        assertThat(remembered.summary()).isEqualTo("聊了旅行计划");
        assertThat(remembered.memorable()).isTrue();

        CompanionChatEpisode smallTalk = episode(5L, 1, 2, 10, 20, START, START, "   ", null, null);
        assertThat(smallTalk.summary()).isEmpty();
        assertThat(smallTalk.memorable()).isFalse();
    }

    @Test
    void rejectsInvalidIdentity() {
        assertThatThrownBy(() -> episode(0L, 1, 2, 10, 20, START, END, "x", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> episode(null, 0, 2, 10, 20, START, END, "x", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> episode(null, 1, 0, 10, 20, START, END, "x", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> episode(null, 1, 2, 0, 20, START, END, "x", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> episode(null, 1, 2, 10, 0, START, END, "x", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsEndingBeforeStarting() {
        assertThatThrownBy(() -> episode(null, 1, 2, 10, 20, END, START, "x", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsTooLongOrControlCharacterSummary() {
        String tooLong = "绫".repeat(CompanionChatEpisode.MAX_SUMMARY_CODE_POINTS + 1);
        assertThatThrownBy(() -> episode(null, 1, 2, 10, 20, START, END, tooLong, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> episode(null, 1, 2, 10, 20, START, END, "第一行\u0007", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(episode(null, 1, 2, 10, 20, START, END,
                "绫".repeat(CompanionChatEpisode.MAX_SUMMARY_CODE_POINTS), null, null).memorable()).isTrue();
    }

    @Test
    void rejectsTooLongModelIdentity() {
        String tooLong = "m".repeat(65);
        assertThatThrownBy(() -> episode(null, 1, 2, 10, 20, START, END, "x", tooLong, "qwen"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> episode(null, 1, 2, 10, 20, START, END, "x", "dashscope", tooLong))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(episode(null, 1, 2, 10, 20, START, END, "x", "m".repeat(64), "m".repeat(64)).modelCode())
                .hasSize(64);
    }
}
