package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import lombok.RequiredArgsConstructor;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RequiredArgsConstructor
public class RecallVisibility {
    record Visible(Map<Long,Asset> assets, Map<Long,Picture> pictures) {}
    private final AssetRepository assets;
    private final PictureMapper pictures;

    Map<Long,AssetSegment> currentSegments(RecallSearch search, RecallScope scope, List<Long> ids) {
        var visible = load(search, scope, ids);
        var byId = assets.findSegmentsByIds(visible.assets().keySet().stream().map(search.segmentOf()::get).toList());
        Map<Long,AssetSegment> segments = new HashMap<>();
        for (var id : visible.assets().keySet()) {
            var segment = byId.get(search.segmentOf().get(id));
            if (segment != null && segment.assetId() == id) segments.put(id,segment);
        }
        return segments;
    }

    Visible load(RecallSearch s,RecallScope scope,List<Long> ids) {
        var ready=assets.existingReadySegments(ids.stream().map(s.segmentOf()::get).filter(Objects::nonNull).toList());
        Map<Long,Asset> valid=assets.findByIds(ids).stream().filter(a -> a.status()==AssetStatus.READY &&
                ready.contains(s.segmentOf().get(a.id())) && (a.origin()==AssetOrigin.DEVICE ? a.ownerUserId()==scope.userId()
                        : scope.spaceIds().contains(a.spaceId()))).collect(Collectors.toMap(Asset::id, Function.identity()));
        List<Long> cloud=valid.values().stream().map(Asset::pictureId).filter(Objects::nonNull).toList();
        Map<Long,Picture> images=new HashMap<>();
        if(!cloud.isEmpty()) pictures.selectByIds(cloud).forEach(p -> images.put(p.getId(),p));
        valid.values().removeIf(a -> a.origin()==AssetOrigin.CLOUD &&
                (!images.containsKey(a.pictureId()) || !Objects.equals(images.get(a.pictureId()).getSpaceId(),a.spaceId())));
        return new Visible(valid,images);
    }
}
