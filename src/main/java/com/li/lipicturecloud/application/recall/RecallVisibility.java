package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.mapper.DocumentMapper;
import com.li.lipicturecloud.model.entity.Document;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import lombok.RequiredArgsConstructor;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RequiredArgsConstructor
public class RecallVisibility {
    record Visible(Map<Long,Asset> assets, Map<Long,Picture> pictures, Map<Long,Document> documents,
                   Map<Long, DeviceSourceView> sources) {}
    record CurrentSegment(Understanding understanding, AssetKind kind) {}
    private final AssetRepository assets;
    private final PictureMapper pictures;

    private final DocumentMapper documents;
    private final DeviceSourceLookup sources;

    public RecallVisibility(AssetRepository assets, PictureMapper pictures, DocumentMapper documents) {
        this(assets, pictures, documents, null);
    }

    Map<Long, CurrentSegment> currentSegments(RecallSearch search, RecallScope scope, List<Long> ids) {
        var visible = load(search, scope, ids);
        var byId = assets.findSegmentsByIds(visible.assets().keySet().stream().map(search.segmentOf()::get).toList());
        Map<Long, CurrentSegment> segments = new HashMap<>();
        for (var asset : visible.assets().values()) {
            long id = asset.id();
            var segment = byId.get(search.segmentOf().get(id));
            if (segment != null && segment.assetId() == id) {
                segments.put(id, new CurrentSegment(candidate(search, visible, asset, segment), asset.kind()));
            }
        }
        return segments;
    }

    Visible load(RecallSearch s,RecallScope scope,List<Long> ids) {
        var ready=assets.existingReadySegments(ids.stream().map(s.segmentOf()::get).filter(Objects::nonNull).toList());
        Map<Long,Asset> valid=assets.findByIds(ids).stream().filter(a -> a.status()==AssetStatus.READY &&
                ready.contains(s.segmentOf().get(a.id())) && (a.origin()==AssetOrigin.DEVICE ? a.ownerUserId()==scope.userId()
                        : scope.spaceIds().contains(a.spaceId()))).collect(Collectors.toMap(Asset::id, Function.identity()));
        Map<Long, DeviceSourceView> details = Map.of();
        if (sources != null) {
            Set<Long> idsToCheck = valid.values().stream().filter(a -> a.origin() == AssetOrigin.DEVICE)
                    .map(Asset::sourceId).filter(Objects::nonNull).collect(Collectors.toSet());
            Set<Long> live;
            if (idsToCheck.isEmpty()) {
                live = Set.of();
            } else if (sources instanceof DeviceSourceLookup.Detailed lookup) {
                details = lookup.describe(scope.userId(), idsToCheck);
                live = details.keySet();
            } else {
                live = sources.liveSources(idsToCheck);
            }
            valid.values().removeIf(a -> a.origin() == AssetOrigin.DEVICE
                    && (a.sourceId() == null || !live.contains(a.sourceId())));
        }
        List<Long> cloud=valid.values().stream().map(Asset::pictureId).filter(Objects::nonNull).toList();
        Map<Long,Picture> images=new HashMap<>();
        if(!cloud.isEmpty()) pictures.selectByIds(cloud).forEach(p -> images.put(p.getId(),p));
        List<Long> documentIds=valid.values().stream().filter(a -> a.kind()!=AssetKind.IMAGE)
                .map(Asset::documentId).filter(Objects::nonNull).toList();
        Map<Long,Document> docs=new HashMap<>();
        if (!documentIds.isEmpty()) documents.selectByIds(documentIds).forEach(d -> docs.put(d.getId(),d));
        valid.values().removeIf(a -> a.origin()==AssetOrigin.CLOUD && switch (a.kind()) {
            case IMAGE -> !images.containsKey(a.pictureId()) || !Objects.equals(images.get(a.pictureId()).getSpaceId(),a.spaceId());
            case PDF, TEXT -> !docs.containsKey(a.documentId()) || !Objects.equals(docs.get(a.documentId()).getSpaceId(),a.spaceId());
        });
        return new Visible(valid,images,docs,details);
    }

    static Understanding candidate(RecallSearch search,Visible visible,Asset asset,AssetSegment segment) {
        String name = asset.kind()!=AssetKind.IMAGE ? visible.documents().get(asset.documentId()).getName() : null;
        String evidence = search.pagesOf().getOrDefault(asset.id(),List.of()).stream()
                .filter(p -> p.segmentId()==segment.id()).map(RecallSearch.PageRef::evidence).findFirst().orElse("");
        return RecallCandidates.of(asset,name,segment,evidence);
    }
}
