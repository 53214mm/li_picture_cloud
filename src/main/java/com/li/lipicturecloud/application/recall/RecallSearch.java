package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
/** 会话基础信息：创建时写一次，之后只读。 */
public record RecallSearch(String id, long userId, String query, Instant createdAt, View initialView,
                           List<Long> rankedAssetIds, Map<Long, List<String>> hitTerms,
                           Map<Long, Long> segmentOf, long pendingInScope) {
    public RecallSearch { if (initialView == null) initialView = View.ONE; }
    public enum View { ONE, MANY }
}
