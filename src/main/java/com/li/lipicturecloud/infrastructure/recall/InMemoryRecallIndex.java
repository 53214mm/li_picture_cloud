package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.recall.AssetOrigin;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryRecallIndex implements RecallIndex {
    private final ConcurrentHashMap<Long, IndexedSegment> segments = new ConcurrentHashMap<>();

    @Override
    public void upsert(List<IndexedSegment> batch) {
        for (IndexedSegment s : batch) segments.put(s.segmentId(), s);
    }

    @Override
    public void removeSegments(Collection<Long> ids) {
        ids.forEach(segments::remove);
    }

    @Override
    public void removeByAsset(long assetId) {
        segments.values().removeIf(s -> s.assetId() == assetId);
    }

    @Override
    public List<RecallHit> search(RecallScope scope, float[] vector, Set<String> terms, int limit) {
        var counts = new java.util.HashMap<Long,Integer>();
        return segments.values().stream()
                .filter(s -> s.origin() == AssetOrigin.DEVICE ? s.ownerUserId() == scope.userId()
                        : scope.spaceIds().contains(s.spaceId()))
                .map(s -> hit(s, vector, terms))
                .sorted(Comparator.comparingDouble(RecallHit::score).reversed().thenComparingLong(RecallHit::segmentId))
                .filter(h -> counts.merge(h.assetId(),1,Integer::sum) <= SEGMENTS_PER_ASSET)
                .limit(Math.clamp(limit, 0, MAX_SEGMENTS)).toList();
    }

    private RecallHit hit(IndexedSegment s, float[] vector, Set<String> terms) {
        double desc = RecallScoring.cosine(vector, s.descVector());
        double text = RecallScoring.cosine(vector, s.textVector());
        double lexical = RecallScoring.lexical(terms, s.terms());
        return new RecallHit(s.segmentId(), s.assetId(), RecallScoring.score(desc, text, lexical), desc, text, lexical);
    }

    @Override
    public List<RecallHit> documentPageScores(RecallScope scope, float[] vector, Set<String> terms, Set<Long> documentAssets) {
        return segments.values().stream().filter(s -> documentAssets.contains(s.assetId()))
                .filter(s -> s.origin() == AssetOrigin.CLOUD && scope.spaceIds().contains(s.spaceId()))
                .map(s -> hit(s, vector, terms))
                .sorted(Comparator.comparingDouble(RecallHit::score).reversed().thenComparingLong(RecallHit::segmentId))
                .toList();
    }
}
