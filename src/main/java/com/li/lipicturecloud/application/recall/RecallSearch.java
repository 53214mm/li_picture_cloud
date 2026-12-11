package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
/** 会话基础信息：创建时写一次，之后只读。 */
public record RecallSearch(String id, long userId, String query, Instant createdAt, View initialView,
                           List<Long> rankedAssetIds, Map<Long, List<String>> hitTerms,
                           Map<Long, Long> segmentOf, long pendingInScope,
                           Map<Long,List<PageRef>> pagesOf, Map<Long,Integer> morePagesOf) {
    public record PageRef(long segmentId, int pageNo, String evidence) {}
    public RecallSearch {
        if (initialView == null) initialView = View.ONE;
        if (pagesOf == null) pagesOf = Map.of();
        if (morePagesOf == null) morePagesOf = Map.of();
    }
    public RecallSearch(String id,long userId,String query,Instant at,View view,List<Long> ids,
                       Map<Long,List<String>> terms,Map<Long,Long> segments,long pending) {
        this(id,userId,query,at,view,ids,terms,segments,pending,Map.of(),Map.of());
    }
    public enum View { ONE, MANY }
}
