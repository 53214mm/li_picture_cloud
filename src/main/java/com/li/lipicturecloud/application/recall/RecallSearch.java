package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record RecallSearch(String id, long userId, String query, Instant createdAt,
                           List<Long> rankedAssetIds,           // 检索前 200，按分数降序（同一素材只保留最高的段）
                           Map<Long, List<String>> hitTerms,    // assetId → 命中的查询词（兜底理由用）
                           Map<Long, Long> segmentOf, PickState pickState, List<PickModel.Pick> picks, String note, long pendingInScope) {
    public enum PickState { RUNNING, DONE, TIMED_OUT, FAILED }
}
