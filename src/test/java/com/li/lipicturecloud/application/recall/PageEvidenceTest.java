package com.li.lipicturecloud.application.recall;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PageEvidenceTest {
    @Test void cutsAroundTheDensestMatch() {
        String page = "前言".repeat(40) + "值得注意的是，青铜罗盘协议在这一节里第一次被正式提出。" + "结尾".repeat(40);
        String e = PageEvidence.of(page, "", RecallTerms.of("青铜罗盘协议"));
        assertThat(e).startsWith("…").endsWith("…").contains("青铜罗盘协议");
        assertThat(e.codePointCount(0, e.length())).isLessThanOrEqualTo(92);
    }
    @Test void fallsBackToPageStartThenSummary() {
        assertThat(PageEvidence.of("第一行正文", "模型说明", Set.of("无关"))).isEqualTo("第一行正文");
        assertThat(PageEvidence.of("", "一张扫描的周报", Set.of("无关"))).isEqualTo("一张扫描的周报");
    }
    @Test void neverSplitsSurrogatePairs() {
        var evidence=PageEvidence.of("𠀀".repeat(31)+"灯"+"𠀀".repeat(65),"",Set.of("灯"));
        assertThat(evidence.codePoints().noneMatch(c -> c>=0xd800 && c<=0xdfff)).isTrue();
    }
}
