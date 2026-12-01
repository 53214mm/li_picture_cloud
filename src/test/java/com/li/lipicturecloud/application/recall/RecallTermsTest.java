package com.li.lipicturecloud.application.recall;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RecallTermsTest {
    @Test
    void matchesExperimentTermsExactly() {
        assertThat(RecallTerms.of("黑底的报错，提到了数据库连接")).containsExactlyInAnyOrder(
                "了数", "到了", "库连", "底的", "报错", "据库", "提到", "数据", "的报", "连接", "黑底");
        assertThat(RecallTerms.of("Communications link failure"))
                .containsExactlyInAnyOrder("communications", "failure", "link");
        assertThat(RecallTerms.of("微信的聊天截图"))
                .containsExactlyInAnyOrder("信的", "天截", "微信", "截图", "的聊", "聊天");
        assertThat(RecallTerms.of("IntelliJ IDEA 里 module-info.java 报错 a b"))
                .containsExactlyInAnyOrder("idea", "intellij", "module-info.java", "报错");
    }

    @Test
    void emptyAndNullGiveEmptySet() {
        assertThat(RecallTerms.of("")).isEmpty();
        assertThat(RecallTerms.of(null)).isEmpty();
    }
}
