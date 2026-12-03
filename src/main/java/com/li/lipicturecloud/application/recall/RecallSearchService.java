package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import static com.li.lipicturecloud.application.recall.PickResult.State.*;

@Slf4j
@RequiredArgsConstructor
public class RecallSearchService {
    public record Created(String searchId,String view,long pendingInScope) {}
    public record Results(List<RecallResultItem> items,int shownCount,Integer totalCount,boolean done,long pendingInScope,String note) {}
    private record Visible(Map<Long,Asset> assets,Map<Long,Picture> pictures) {}
    private final RecallScopeResolver scopes;
    private final AssetRepository assets;
    private final RecallIndex index;
    private final PictureMapper pictures;
    private final RecallQuota quota;
    private final RecallEmbedder embedder;
    private final PickModel picker;
    private final RecallSearchStore store;
    private final ModelUsageService usage;
    private final Clock clock;
    private final Executor executor;
    private final Duration timeout;
    private final String modelName;

    public Created create(long userId,String input) {
        String query=input == null ? "" : input.strip();
        ThrowUtils.throwIf(query.isEmpty() || query.codePointCount(0,query.length()) > 200, ErrorCode.PARAMS_ERROR,"请用 1～200 字描述");
        var debitDay = quota.forCurrentDay();
        ThrowUtils.throwIf(!debitDay.tryAcquire(RecallQuota.Kind.SEARCH,userId),ErrorCode.OPERATION_ERROR,"今天找图次数已用完");
        var scope=scopes.resolve(userId);
        var terms=RecallTerms.of(query);
        List<RecallHit> hits;
        try {
            hits = index.search(scope, embedder.embedAll(List.of(query)).getFirst(), terms, 200);
        } catch (RuntimeException unavailable) {
            debitDay.release(RecallQuota.Kind.SEARCH, userId);
            log.warn("recall_search_unavailable error={}", unavailable.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "绫页暂时连不上，请稍后再试");
        }
        Set<Long> ready=assets.existingReadySegments(hits.stream().map(RecallHit::segmentId).toList());
        Map<Long,Long> versions=new LinkedHashMap<>();
        for (var hit:hits) if (ready.contains(hit.segmentId())) versions.putIfAbsent(hit.assetId(),hit.segmentId());
        Map<Long,AssetSegment> segments=assets.findFirstSegments(versions.keySet());
        Map<Long,List<String>> matches=new HashMap<>();
        versions.entrySet().removeIf(e -> {
            var s=segments.get(e.getKey());
            if (s==null || s.id()!=e.getValue()) return true;
            Set<String> segmentTerms=RecallTerms.of(RecallDocuments.fullText(s.understanding()));
            matches.put(e.getKey(),terms.stream().filter(segmentTerms::contains).limit(3).toList());
            return false;
        });
        var ranked=List.copyOf(versions.keySet());
        long pending=assets.countUnready(userId,scope.spaceIds());
        var search = new RecallSearch(UUID.randomUUID().toString(), userId, query, clock.instant(),
                RecallSearch.View.ONE, ranked, matches, versions, pending);
        store.save(search);
        ensurePick(search);
        return new Created(search.id(),"one",pending);
    }

    private void ensurePick(RecallSearch s) {
        if (store.findPick(s.id()).isPresent() || !store.tryStart(s.id(), "pick")) return;
        if (s.rankedAssetIds().isEmpty()) {
            store.savePick(s.id(), finished(DONE, List.of(), "没有找到"));
            return;
        }
        store.savePick(s.id(), finished(RUNNING, List.of(), null));
        startPicking(s);
    }

    private void startPicking(RecallSearch s) {
        try {
            CompletableFuture.supplyAsync(() -> pick(s),executor)
                    .orTimeout(timeout.toMillis(),TimeUnit.MILLISECONDS)
                    .whenComplete((result,error) -> {
                        if(error==null) store.savePick(s.id(), result);
                        else finishFailure(s,error);
                    });
        } catch (RejectedExecutionException busy) { finishFailure(s,busy); }
    }

    private void finishFailure(RecallSearch s,Throwable error) {
        Throwable cause=error instanceof CompletionException ? error.getCause() : error;
        var state=cause instanceof TimeoutException ? TIMED_OUT : FAILED;
        store.savePick(s.id(), finished(state,List.of(),"绫页这次没来得及细看，先按相似度给你最接近的几张"));

    }

    private PickResult pick(RecallSearch s) {
        List<Long> top=s.rankedAssetIds().stream().limit(20).toList();
        var visible=visible(s,scopes.resolve(s.userId()),top);
        var segments=assets.findFirstSegments(visible.assets().keySet());
        List<PickModel.Candidate> candidates=new ArrayList<>();
        Map<Integer,Integer> originalNumbers=new HashMap<>();
        for (int i=0;i<top.size();i++) {
            var asset=visible.assets().get(top.get(i));
            var segment=segments.get(top.get(i));
            if(asset==null || segment==null || segment.id()!=s.segmentOf().get(top.get(i))) continue;
            int number=candidates.size()+1;
            candidates.add(new PickModel.Candidate(number,asset.capturedAt(),segment.understanding()));
            originalNumbers.put(number,i+1);
        }
        if(candidates.isEmpty()) return finished(DONE,List.of(),"没有找到");
        PickModel.Result result;
        try {
            result=picker.pick(s.query(),candidates);
        } catch (RuntimeException failure) {
            usage.recordFailure(s.userId(),ModelTask.RECALL_PICK,null,ModelProvider.DASHSCOPE,modelName,
                    CostSource.PLATFORM,"PICK_FAILED");
            throw failure;
        }
        usage.recordSuccess(s.userId(),ModelTask.RECALL_PICK,null,ModelProvider.DASHSCOPE,result.model(),
                CostSource.PLATFORM,new ModelUsageSnapshot(result.inputTokens(),result.outputTokens(),null,null));
        var picks=result.picks().stream().filter(p -> originalNumbers.containsKey(p.number()))
                .map(p -> new PickModel.Pick(originalNumbers.get(p.number()),p.reason())).limit(3).toList();
        return finished(DONE,picks,result.note());
    }

    private PickResult finished(PickResult.State state, List<PickModel.Pick> picks, String note) {
        return new PickResult(state, picks, note, clock.instant());
    }

    @org.springframework.transaction.annotation.Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Results get(long userId,String id,String view) {
        ThrowUtils.throwIf(!"one".equals(view),ErrorCode.PARAMS_ERROR,"这个视图在 B2 提供");
        var s=store.find(id).filter(v -> v.userId()==userId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND_ERROR,"不存在"));
        var scope=scopes.resolve(userId);
        long pending=assets.countUnready(userId,scope.spaceIds());
        var pickResult = store.findPick(id).orElse(new PickResult(RUNNING, List.of(), null, s.createdAt()));
        if(pickResult.state()==RUNNING && clock.instant().isBefore(pickResult.updatedAt().plus(timeout).plusSeconds(1))) {
            return new Results(List.of(),0,null,false,pending,null);
        }
        boolean fallback=pickResult.state()!=DONE;
        List<Long> ranked=s.rankedAssetIds();
        var visible=visible(s,scope,ranked);
        boolean changed=ranked.stream().limit(20).anyMatch(a -> !visible.assets().containsKey(a));
        Map<Long,String> chosen=new LinkedHashMap<>();
        if(fallback) {
            ranked.stream().filter(visible.assets()::containsKey).limit(3).forEach(a -> chosen.put(a,literal(s,a)));
        } else {
            for(var pick:pickResult.picks()) {
                if(pick.number()<1 || pick.number()>Math.min(20,ranked.size())) continue;
                long a=ranked.get(pick.number()-1);
                if(visible.assets().containsKey(a)) chosen.put(a,changed?literal(s,a):pick.reason());
            }
        }
        var items=chosen.entrySet().stream().map(e -> {
            var a=visible.assets().get(e.getKey());
            var p=visible.pictures().get(a.pictureId());
            String thumbnail=p==null?null:p.getThumbnailUrl();
            if(p!=null && (thumbnail==null || thumbnail.isBlank())) thumbnail=p.getUrl();
            return new RecallResultItem(a.id(),a.origin().name(),a.pictureId(),thumbnail,a.width(),a.height(),
                    a.capturedAt(),p==null?a.fileName():p.getName(),e.getValue());
        }).toList();
        String note=changed?(items.isEmpty()?"没有找到":null):pickResult.note();
        if(fallback && note==null) note="绫页这次没来得及细看，先按相似度给你最接近的几张";
        return new Results(items,items.size(),items.size(),true,pending,note);
    }

    private String literal(RecallSearch s,long a) {
        var words=s.hitTerms().getOrDefault(a,List.of());
        return words.isEmpty()?"和你的描述最接近":"和你的描述最接近（命中："+String.join("、",words)+"）";
    }

    private Visible visible(RecallSearch s,RecallScope scope,List<Long> ids) {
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
