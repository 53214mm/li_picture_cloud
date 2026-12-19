package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.application.device.DesktopContext;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.config.RecallProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static com.li.lipicturecloud.application.recall.PickResult.State.*;

@Slf4j
@RequiredArgsConstructor
public class RecallSearchService {
    static final String FALLBACK_NOTE = "绫页这次没来得及细看，先按相似度给你最接近的几张";
    static final String FALLBACK_NOTE_WITH_DOCUMENTS = "绫页这次没来得及细看，先按相似度给你最接近的几条结果";

    public record Created(String searchId,String view,long pendingInScope) {}
    public record Results(List<RecallResultItem> items,int shownCount,Integer totalCount,boolean done,long pendingInScope,String note,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean hasMore,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Integer nextCursor,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT) boolean pickUnavailable,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<KeptItem> kept) {
        public Results(List<RecallResultItem> items, int shownCount, Integer totalCount, boolean done,
                       long pendingInScope, String note, Boolean hasMore, Integer nextCursor, boolean pickUnavailable) {
            this(items, shownCount, totalCount, done, pendingInScope, note, hasMore, nextCursor, pickUnavailable, null);
        }

        public Results withKept(List<KeptItem> selected) {
            return new Results(items, shownCount, totalCount, done, pendingInScope, note, hasMore, nextCursor,
                    pickUnavailable, selected);
        }
    }
    private final RecallScopeResolver scopes;
    private final AssetRepository assets;
    private final RecallIndex index;
    private final RecallVisibility visibility;
    private final RecallQuota quota;
    private final RecallEmbedder embedder;
    private final PickModel picker;
    private final RecallSearchStore store;
    private final ModelUsageService usage;
    private final Clock clock;
    private final Executor executor;
    private final Duration timeout;
    private final String modelName;

    private final IntentModel classifier;
    private final RecallJudgeRunner judge;
    private final Executor intentExecutor;
    private final Executor coordinator;
    private final RecallProperties config;
    private KeepLookup keepLookup = KeepLookup.NONE;

    @Autowired(required = false)
    public void setKeepLookup(KeepLookup lookup) {
        this.keepLookup = lookup;
    }

    public Created create(long userId,String input) {
        return create(userId, input, null);
    }

    public Created createForDesktop(DesktopContext who, String input) {
        return create(who.userId(), input, who);
    }

    private Created create(long userId, String input, DesktopContext desktop) {
        String query=input == null ? "" : input.strip();
        ThrowUtils.throwIf(query.isEmpty() || query.codePointCount(0,query.length()) > 200, ErrorCode.PARAMS_ERROR,"请用 1～200 字描述");
        var debitDay = quota.forCurrentDay();
        ThrowUtils.throwIf(!debitDay.tryAcquire(RecallQuota.Kind.SEARCH,userId),ErrorCode.OPERATION_ERROR,"今天找图次数已用完");
        var intent = classify(userId, query);
        var scope=scopes.resolve(userId);
        var terms=RecallTerms.of(query);
        List<RecallHit> hits;
        float[] vector;
        try {
            vector = embedder.embedAll(List.of(query)).getFirst();
            hits = index.search(scope, vector, terms, RecallIndex.MAX_SEGMENTS);
        } catch (RuntimeException unavailable) {
            throw unavailable(debitDay,userId,unavailable);
        }
        Set<Long> ready=assets.existingReadySegments(hits.stream().map(RecallHit::segmentId).toList());
        Map<Long,Long> versions=new LinkedHashMap<>();
        for (var hit:hits) {
            if (ready.contains(hit.segmentId())) versions.putIfAbsent(hit.assetId(),hit.segmentId());
            if (versions.size() == 200) break;
        }
        Map<Long,AssetSegment> segments=assets.findSegmentsByIds(versions.values());
        Map<Long,List<String>> matches=new HashMap<>();
        versions.entrySet().removeIf(e -> {
            var s=segments.get(e.getValue());
            if (s==null || s.assetId()!=e.getKey()) return true;
            Set<String> segmentTerms=RecallTerms.of(RecallDocuments.fullText(s.understanding()));
            matches.put(e.getKey(),terms.stream().filter(segmentTerms::contains).limit(3).toList());
            return false;
        });
        DocumentResults documentResults;
        try {
            documentResults = documentResults(scope,query,vector,terms,hits,versions,ready);
        } catch (RuntimeException unavailable) {
            throw unavailable(debitDay,userId,unavailable);
        }
        var ranked=List.copyOf(versions.keySet());
        long pending=assets.countUnready(userId,scope.spaceIds());
        var search = new RecallSearch(UUID.randomUUID().toString(), userId, query, clock.instant(),
                intent.join(), ranked, matches, versions, pending,documentResults.pages(),documentResults.more());
        store.save(search);
        if (desktop != null) {
            try {
                keepLookup.remember(search.id(), desktop, vector, terms);
            } catch (RuntimeException e) {
                log.warn("keep_remember_failed error={}", e.getClass().getSimpleName());
            }
        }
        if (search.initialView() == RecallSearch.View.ONE) ensurePick(search);
        else ensureJudge(search);
        return new Created(search.id(), search.initialView().name().toLowerCase(Locale.ROOT), pending);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Results getForDesktop(DesktopContext who, String id, String view, int cursor) {
        if (cursor != 0 || keepLookup == KeepLookup.NONE) return get(who.userId(), id, view, cursor);
        KeepLookup.Ticket ticket;
        try {
            ticket = keepLookup.begin(id, who);
        } catch (RuntimeException e) {
            log.warn("keep_begin_failed error={}", e.getClass().getSimpleName());
            ticket = null;
        }
        var ordinary = get(who.userId(), id, view, cursor);
        if (ticket == null) return ordinary.withKept(List.of());
        try {
            var records = keepLookup.recall(ticket);
            if (records.isEmpty()) return ordinary.withKept(List.of());
            var images = new KeepAssets(assets, scopes, visibility).view(who.userId(),
                    records.stream().map(KeepLookup.KeptRecord::assetId).toList());
            return ordinary.withKept(records.stream()
                    .filter(k -> Objects.equals(images.segments().get(k.assetId()), k.segmentId()))
                    .map(k -> KeptItem.from(k, item(images.search(), Set.of(), images.visible(), k.assetId(), null)))
                    .toList());
        } catch (RuntimeException e) {
            log.warn("keep_recall_failed error={}", e.getClass().getSimpleName());
            return ordinary.withKept(List.of());
        }
    }

    private CompletableFuture<RecallSearch.View> classify(long userId, String query) {
        CompletableFuture<IntentModel.Result> future;
        try {
            future = CompletableFuture.supplyAsync(() -> classifier.classify(query), intentExecutor)
                    .orTimeout(config.intentTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException busy) {
            future = CompletableFuture.failedFuture(busy);
        }
        return future.handle((result, error) -> {
            if (error != null) {
                usage.recordFailure(userId, ModelTask.RECALL_INTENT, null, ModelProvider.DASHSCOPE,
                        config.intentModel(), CostSource.PLATFORM, "INTENT_FAILED");
                return RecallSearch.View.MANY;
            }
            usage.recordSuccess(userId, ModelTask.RECALL_INTENT, null, ModelProvider.DASHSCOPE,
                    result.model(), CostSource.PLATFORM, new ModelUsageSnapshot(result.inputTokens(), result.outputTokens(), null, null));
            return result.intent() == IntentModel.Intent.ONE ? RecallSearch.View.ONE : RecallSearch.View.MANY;
        });
    }

    private void ensureJudge(RecallSearch s) {
        if (store.findJudge(s.id()).isPresent() || !store.tryStart(s.id(), "judge")) return;
        var started = new JudgeProgress(JudgeProgress.State.RUNNING, 0, 0, 0, List.of(), clock.instant());
        store.saveJudge(s.id(), started);
        try {
            coordinator.execute(() -> {
                try { judge.run(s); }
                catch (RuntimeException e) { failJudge(s, started); }
            });
        } catch (RejectedExecutionException busy) { failJudge(s, started); }
    }

    private void failJudge(RecallSearch s, JudgeProgress started) {
        var current = store.findJudge(s.id()).orElse(started);
        store.saveJudge(s.id(), new JudgeProgress(JudgeProgress.State.FAILED, current.judgedBatches(),
                current.emptyRun(), current.failedBatches(), current.matches(), clock.instant()));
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
        store.savePick(s.id(), finished(state, List.of(), FALLBACK_NOTE));
    }

    private PickResult pick(RecallSearch s) {
        List<Long> top=s.rankedAssetIds().stream().limit(20).toList();
        var visible=visibility.load(s,scopes.resolve(s.userId()),top);
        var segments=assets.findSegmentsByIds(visible.assets().keySet().stream().map(s.segmentOf()::get).toList());
        List<PickModel.Candidate> candidates=new ArrayList<>();
        Map<Integer,Integer> originalNumbers=new HashMap<>();
        for (int i=0;i<top.size();i++) {
            var asset=visible.assets().get(top.get(i));
            var segment=segments.get(s.segmentOf().get(top.get(i)));
            if(asset==null || segment==null || segment.assetId()!=asset.id()) continue;
            int number=candidates.size()+1;
            candidates.add(new PickModel.Candidate(number, asset.capturedAt(),
                    RecallVisibility.candidate(s, visible, asset, segment), asset.kind() != AssetKind.IMAGE,
                    asset.kind() == AssetKind.TEXT));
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
        String note = result.note();
        if (candidates.stream().anyMatch(PickModel.Candidate::document)) {
            note = picks.isEmpty() ? "没有找到" : null;
        }
        return finished(DONE, picks, note);
    }

    private PickResult finished(PickResult.State state, List<PickModel.Pick> picks, String note) {
        return new PickResult(state, picks, note, clock.instant());
    }

    @org.springframework.transaction.annotation.Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Results get(long userId,String id,String view) {
        return get(userId,id,view,0);
    }

    @org.springframework.transaction.annotation.Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Results get(long userId,String id,String view,int cursor) {
        boolean many = "many".equalsIgnoreCase(view);
        ThrowUtils.throwIf(!many && !"one".equalsIgnoreCase(view),ErrorCode.PARAMS_ERROR,"视图应为 one 或 many");
        var s=store.find(id).filter(v -> v.userId()==userId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND_ERROR,"不存在"));
        var scope=scopes.resolve(userId);
        long pending=assets.countUnready(userId,scope.spaceIds());
        if (many) {
            ensureJudge(s);
            return many(s, scope, cursor, pending);
        }
        ensurePick(s);
        var pickResult = store.findPick(id).orElse(new PickResult(RUNNING, List.of(), null, s.createdAt()));
        if(pickResult.state()==RUNNING && clock.instant().isBefore(pickResult.updatedAt().plus(timeout).plusSeconds(1))) {
            return new Results(List.of(),0,null,false,pending,null,null,null,false);
        }
        boolean fallback=pickResult.state()!=DONE;
        List<Long> ranked=s.rankedAssetIds();
        var visible=visibility.load(s,scope,ranked);
        boolean changed=ranked.stream().limit(20).anyMatch(a -> !visible.assets().containsKey(a));
        Map<Long,String> chosen=new LinkedHashMap<>();
        if(fallback) {
            // 仅用最佳段的字面命中决定文档是否参与兜底，位置和依据仍取自本次会话。
            ranked.stream().filter(visible.assets()::containsKey)
                    .filter(idToShow -> visible.assets().get(idToShow).kind() == AssetKind.IMAGE
                            || !s.hitTerms().getOrDefault(idToShow, List.of()).isEmpty())
                    .limit(3).forEach(idToShow -> chosen.put(idToShow,literal(s,idToShow)));
        } else {
            for(var pick:pickResult.picks()) {
                if(pick.number()<1 || pick.number()>Math.min(20,ranked.size())) continue;
                long a=ranked.get(pick.number()-1);
                if(visible.assets().containsKey(a)) chosen.put(a,changed?literal(s,a):pick.reason());
            }
        }
        var currentPages = readyPages(s,chosen.keySet());
        var items = chosen.entrySet().stream().map(e -> item(s,currentPages,visible, e.getKey(), e.getValue())).toList();
        String note=changed?(items.isEmpty()?"没有找到":null):pickResult.note();
        boolean unavailableWithoutItems = fallback && items.isEmpty();
        if (unavailableWithoutItems) {
            note = "绫页这次没来得及细看，也没找到字面上对得上的内容，可以稍后再试";
        } else if (fallback) {
            boolean hasDocument = items.stream().anyMatch(item -> !"IMAGE".equals(item.kind()));
            note = hasDocument ? FALLBACK_NOTE_WITH_DOCUMENTS : FALLBACK_NOTE;
        }
        return new Results(items,items.size(),items.size(),true,pending,note,null,null,unavailableWithoutItems);
    }

    private String literal(RecallSearch s,long a) {
        var words=s.hitTerms().getOrDefault(a,List.of());
        return words.isEmpty()?"和你的描述最接近":"和你的描述最接近（命中："+String.join("、",words)+"）";
    }

    private Results many(RecallSearch s, RecallScope scope, int cursor, long pending) {
        var progress = store.findJudge(s.id()).orElseGet(() ->
                new JudgeProgress(JudgeProgress.State.RUNNING, 0, 0, 0, List.of(), s.createdAt()));
        var state = progress.state();
        if (state == JudgeProgress.State.RUNNING && progress.updatedAt().isBefore(
                clock.instant().minus(config.judgeTimeout().multipliedBy(2)).minusSeconds(10))) {
            state = JudgeProgress.State.FAILED;
        }
        var matches = progress.matches();
        var ranked = s.rankedAssetIds();
        var visible = visibility.load(s, scope, ranked);
        Set<Long> hideReason = new HashSet<>();
        for (int i = 0; i < ranked.size(); i += config.judgeBatchSize()) {
            var batch = ranked.subList(i, Math.min(ranked.size(), i + config.judgeBatchSize()));
            if (!visible.assets().keySet().containsAll(batch)) hideReason.addAll(batch);
        }
        var currentPages = readyPages(s,visible.assets().keySet());
        int start = Math.clamp(cursor, 0, matches.size());
        int next = start;
        int shown = 0;
        int visibleCount = 0;
        List<RecallResultItem> items = new ArrayList<>();
        for (int i = 0; i < matches.size(); i++) {
            var match = matches.get(i);
            if (!visible.assets().containsKey(match.assetId())) continue;
            visibleCount++;
            if (i < start) {
                shown++;
            } else if (items.size() < config.manyPageSize()) {
                items.add(item(s,currentPages,visible, match.assetId(), hideReason.contains(match.assetId()) ? "" : match.reason()));
                shown++;
                next = i + 1;
            }
        }
        if (shown == visibleCount) next = matches.size();
        boolean done = state != JudgeProgress.State.RUNNING;
        Integer total = state == JudgeProgress.State.DONE ? visibleCount : null;
        String note = state == JudgeProgress.State.FAILED ? "绫页有一部分没看完，先给你看已经找到的"
                : done && visibleCount == 0 ? "没有找到" : null;
        return new Results(items, shown, total, done, pending, note, !done || shown < visibleCount, next, false);
    }

    private Set<Long> readyPages(RecallSearch s,Collection<Long> ids) {
        var pageIds=ids.stream().flatMap(id -> s.pagesOf().getOrDefault(id,List.of()).stream())
                .map(RecallSearch.PageRef::segmentId).toList();
        return pageIds.isEmpty() ? Set.of() : assets.existingReadySegments(pageIds);
    }

    private RecallResultItem item(RecallSearch s,Set<Long> ready,RecallVisibility.Visible visible, long id, String reason) {
        var asset = visible.assets().get(id);
        if (asset.kind() != AssetKind.IMAGE) {
            var refs = s.pagesOf().getOrDefault(id, List.of()).stream().filter(p -> ready.contains(p.segmentId())).toList();
            var document = visible.documents().get(asset.documentId());
            int more = s.morePagesOf().getOrDefault(id, 0);
            if (asset.kind() == AssetKind.TEXT) {
                var sections = refs.stream().map(p -> new RecallResultItem.SectionHit(p.pageNo(), Objects.toString(p.heading(), ""),
                        p.evidence(), Boolean.TRUE.equals(p.exact()), p.offset() == null ? 0 : p.offset(),
                        p.length() == null ? 0 : p.length())).toList();
                return new RecallResultItem(id, asset.origin().name(), null, null, null, null, asset.capturedAt(),
                        document.getName(), reason, "TEXT", asset.documentId(), List.of(), more, null, null, null, document.getFormat(), sections);
            }
            var pages = refs.stream().map(p -> new RecallResultItem.PageHit(p.pageNo(), p.evidence())).toList();
            return new RecallResultItem(id, asset.origin().name(), null, null, null, null, asset.capturedAt(),
                    document.getName(), reason, "PDF", asset.documentId(), pages, more);
        }
        if (asset.origin() == AssetOrigin.DEVICE && asset.sourceId() != null) {
            var source = visible.sources().get(asset.sourceId());
            if (source != null) {
                return new RecallResultItem(id, asset.origin().name(), null, null, asset.width(), asset.height(),
                        asset.capturedAt(), asset.fileName(), reason, "IMAGE", null, List.of(), 0,
                        source.deviceId(), source.deviceName(), source.status());
            }
        }
        var picture = visible.pictures().get(asset.pictureId());
        String thumbnail = picture == null ? null : picture.getThumbnailUrl();
        if (picture != null && (thumbnail == null || thumbnail.isBlank())) thumbnail = picture.getUrl();
        return new RecallResultItem(id, asset.origin().name(), asset.pictureId(), thumbnail, asset.width(), asset.height(),
                asset.capturedAt(), picture == null ? asset.fileName() : picture.getName(), reason,"IMAGE",null,List.of(),0);
    }

    private BusinessException unavailable(RecallQuota debitDay, long userId, RuntimeException cause) {
        debitDay.release(RecallQuota.Kind.SEARCH, userId);
        log.warn("recall_search_unavailable error={}",cause.getClass().getSimpleName());
        return new BusinessException(ErrorCode.OPERATION_ERROR,"绫页暂时连不上，请稍后再试");
    }

    private record DocumentResults(Map<Long,List<RecallSearch.PageRef>> pages, Map<Long,Integer> more) {}

    private DocumentResults documentResults(RecallScope scope, String query, float[] vector, Set<String> terms, List<RecallHit> hits,
                                            Map<Long,Long> bestSegments, Set<Long> ready) {
        Map<Long,AssetKind> kinds = assets.findByIds(bestSegments.keySet()).stream()
                .filter(asset -> asset.kind()==AssetKind.PDF || asset.kind()==AssetKind.TEXT)
                .collect(java.util.stream.Collectors.toMap(Asset::id, Asset::kind));
        Set<Long> documentIds = kinds.keySet();
        Map<Long,List<RecallHit>> groups = hits.stream().filter(h -> documentIds.contains(h.assetId()) && ready.contains(h.segmentId()))
                .collect(java.util.stream.Collectors.groupingBy(RecallHit::assetId));
        Set<Long> truncated = groups.entrySet().stream()
                .filter(e -> e.getValue().size() == RecallIndex.SEGMENTS_PER_ASSET || hits.size() == RecallIndex.MAX_SEGMENTS)
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        if (!truncated.isEmpty()) {
            var allHits = index.documentPageScores(scope,vector,terms,truncated);
            var current = assets.existingReadySegments(allHits.stream().map(RecallHit::segmentId).toList());
            var allGroups = allHits.stream().filter(h -> current.contains(h.segmentId()))
                    .collect(java.util.stream.Collectors.groupingBy(RecallHit::assetId));
            for (long id : truncated) {
                var complete = allGroups.getOrDefault(id,List.of());
                if (!complete.isEmpty() && complete.getFirst().segmentId() == bestSegments.get(id)) groups.put(id,complete);
            }
        }
        Map<Long,Integer> more = new HashMap<>();
        Map<Long,List<RecallHit>> shown = new HashMap<>();
        Map<Long,List<RecallHit>> textCandidates = new HashMap<>();
        groups.forEach((id, group) -> {
            var eligible=PdfPageHits.eligible(group);
            if (kinds.get(id)==AssetKind.TEXT) { textCandidates.put(id,eligible); return; }
            more.put(id,Math.max(0,eligible.size()-PdfPageHits.MAX_PAGES));
            shown.put(id,eligible.stream().limit(PdfPageHits.MAX_PAGES).toList());
        });
        var wanted = java.util.stream.Stream.concat(shown.values().stream().flatMap(List::stream),
                textCandidates.values().stream().flatMap(c -> c.stream().limit(TextHits.MAX_SCANNED_SEGMENTS)))
                .map(RecallHit::segmentId).toList();
        var segments = assets.findSegmentsByIds(wanted);
        Map<Long,List<RecallSearch.PageRef>> pages = new HashMap<>();
        shown.forEach((id, selected) -> pages.put(id,selected.stream().map(h -> segments.get(h.segmentId()))
                .filter(s -> s != null && s.assetId()==id)
                .map(s -> new RecallSearch.PageRef(s.id(),s.pageNo(),
                        PageEvidence.of(s.understanding().text(),s.understanding().summary(),terms)))
                .sorted(Comparator.comparingInt(RecallSearch.PageRef::pageNo)).toList()));
        textCandidates.forEach((id, eligible) -> {
            var scanned = eligible.stream().limit(TextHits.MAX_SCANNED_SEGMENTS).map(h -> segments.get(h.segmentId()))
                    .filter(s -> s != null && s.assetId()==id)
                    .map(s -> new TextHits.Segment(s.id(),s.pageNo(),s.understanding())).toList();
            var selection = TextHits.select(scanned,query,terms);
            more.put(id,selection.more());
            pages.put(id,selection.shown().stream().map(h -> new RecallSearch.PageRef(h.segmentId(),h.blockNo(),h.evidence(),
                    h.heading(),h.offset(),h.length(),h.exact())).toList());
        });
        return new DocumentResults(pages,more);
    }
}
