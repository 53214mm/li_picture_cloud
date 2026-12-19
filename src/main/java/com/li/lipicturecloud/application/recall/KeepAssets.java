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

    record View(Map<Long, Long> segments, RecallVisibility.Visible visible, RecallSearch search) { }

    public Map<Long, Long> readySegments(long userId, Collection<Long> assetIds) {
        return view(userId, assetIds).segments();
    }

    /** 由调用方提供一致的读取事务，展示与校验共用一次可见性判定。 */
    View view(long userId, Collection<Long> assetIds) {
        var imageIds = assets.findByIds(assetIds).stream()
                .filter(a -> a.kind() == AssetKind.IMAGE).map(a -> a.id()).distinct().toList();
        Map<Long, Long> segments = imageIds.isEmpty() ? Map.of() : assets.firstSegmentIds(imageIds);
        var ids = imageIds.stream().filter(segments::containsKey).toList();
        var search = new RecallSearch("", userId, "", Instant.EPOCH, RecallSearch.View.ONE,
                ids, Map.of(), Map.copyOf(segments), 0);
        if (ids.isEmpty()) {
            return new View(Map.of(), new RecallVisibility.Visible(Map.of(), Map.of(), Map.of(), Map.of()), search);
        }
        var visible = visibility.load(search, scopes.resolve(userId), ids);
        Map<Long, Long> ready = new LinkedHashMap<>();
        for (long id : ids) {
            var asset = visible.assets().get(id);
            if (asset != null && asset.kind() == AssetKind.IMAGE) ready.put(id, segments.get(id));
        }
        return new View(Map.copyOf(ready), visible, search);
    }
}
