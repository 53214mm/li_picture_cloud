package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Understanding;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RecallDocumentsTest {
    private final Understanding full = new Understanding("Communications link failure", "DataGrip", "深色背景，红色报错",
            "数据库连接失败的报错", List.of("MySQL", "报错"));

    @Test
    void describeMatchesExperimentFormat() {
        assertThat(RecallDocuments.describe(full))
                .isEqualTo("数据库连接失败的报错\n软件：DataGrip\n画面：深色背景，红色报错\n关键词：MySQL、报错");
    }

    @Test
    void describeFallsBackToTextWhenModelGaveNothing() {
        Understanding onlyText = new Understanding("x".repeat(600), "", "", "", List.of());
        assertThat(RecallDocuments.describe(onlyText)).hasSize(500);
        assertThat(RecallDocuments.describe(new Understanding("", "", "", "", List.of()))).isEqualTo("（空白截图）");
    }

    @Test
    void textForVectorPrefersTextThenSummaryAndCapsAt2000() {
        assertThat(RecallDocuments.textForVector(full)).isEqualTo("Communications link failure");
        assertThat(RecallDocuments.textForVector(new Understanding("", "", "", "只有说明", List.of()))).isEqualTo("只有说明");
        assertThat(RecallDocuments.textForVector(new Understanding("字".repeat(2500), "", "", "", List.of()))).hasSize(2000);
    }

    @Test
    void fullTextJoinsAllFieldsLikeExperiment() {
        assertThat(RecallDocuments.fullText(full))
                .isEqualTo("数据库连接失败的报错 DataGrip 深色背景，红色报错 MySQL 报错 Communications link failure");
    }
}
