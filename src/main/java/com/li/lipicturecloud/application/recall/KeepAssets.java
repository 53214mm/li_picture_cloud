package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetKind;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.*;

@RequiredArgsConstructor
public class KeepAssets {
    private final AssetRepository assets;
    private final RecallScopeResolver scopes;
    private final RecallVisibility visibility;

    record View(Map<Long, Long> segments, RecallVisibility.Visible visible) { }

    public Map<Long, Long> readySegments(long userId, Collection<Long> assetIds) {
        return view(userId, assetIds).segments();
    }

    /** 由调用方提供一致的读取事务，展示与校验共用一次可见性判定。 */
    View view(long userId, Collection<Long> assetIds) {
        Map<Long, Long> segments = new LinkedHashMap<>();
        for (var asset : assets.findByIds(assetIds)) {
            if (asset.kind() != AssetKind.IMAGE) continue;
            assets.findSegment(asset.id(), 1).ifPresent(segment -> segments.put(asset.id(), segment.id()));
        }
        if (segments.isEmpty()) {
            return new View(Map.of(), new RecallVisibility.Visible(Map.of(), Map.of(), Map.of(), Map.of()));
        }
        var ids = List.copyOf(segments.keySet());
        var search = new RecallSearch("", userId, "", Instant.EPOCH, RecallSearch.View.ONE,
                ids, Map.of(), segments, 0);
        var visible = visibility.load(search, scopes.resolve(userId), ids);
        segments.keySet().removeIf(id -> !visible.assets().containsKey(id)
                || visible.assets().get(id).kind() != AssetKind.IMAGE);
        return new View(Map.copyOf(segments), visible);
    }
}
