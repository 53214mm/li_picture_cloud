package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Supplier;

import static com.li.lipicturecloud.application.keep.KeepApiException.*;
import static com.li.lipicturecloud.application.keep.KeepOps.Outcome.*;

@Slf4j
public class KeepService {
    private final KeepRepository rows;
    private final AssetRepository images;
    private final KeepAssets visible;
    private final DesktopCaller caller;
    private final RecallSearchStore searches;
    private final KeepHits hits;
    private final KeepOps ops;
    private final KeepCleanupQueue queue;
    private final KeepCleaner cleaner;
    private final RecallEmbedder embedder;
    private final KeepIndex pg;
    private final TransactionTemplate write, snapshot;
    private final Clock clock;

    public KeepService(KeepRepository rows,AssetRepository images,KeepAssets visible,DesktopCaller caller,
                       RecallSearchStore searches,KeepHits hits,KeepOps ops,KeepCleanupQueue queue,
                       KeepCleaner cleaner,RecallEmbedder embedder,KeepIndex pg,PlatformTransactionManager manager,Clock clock) {
        this.rows=rows;
        this.images=images;
        this.visible=visible;
        this.caller=caller;
        this.searches=searches;
        this.hits=hits;
        this.ops=ops;
        this.queue=queue;
        this.cleaner=cleaner;
        this.embedder=embedder;
        this.pg=pg;
        this.clock=clock;
        write=new TransactionTemplate(manager);
        write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        snapshot=new TransactionTemplate(manager);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshot.setReadOnly(true);
        snapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public KeepView keep(DesktopContext who,long asset,String searchId,NoteChange note,OptionalLong rev) {
        return checked(() -> {
            var op=KeepOp.start(who.userId(),clock);
            var search=ownSearch(who,searchId);
            boolean plain=search.rankedAssetIds().contains(asset);
            try {
                var base=rows.find(who.userId(),asset);
                long segment=target(who,asset,search,base,rev,plain);
                var text=note.supplied()?note.value():base.map(Keep::note).orElse(null);
                var change=new Change(who,asset,base,segment,search.query(),text,clock.instant().truncatedTo(ChronoUnit.SECONDS));
                var saved=save(op,change);
                quietly(() -> hits.markStale(searchId));
                return saved;
            } catch (KeepApiException e) {
                if (e.getStatus()!=409 || !plain) throw e;
                throw new KeepApiException(409,"KEEP_CHANGED",current(who,asset,search));
            }
        });
    }

    public KeepView editNote(DesktopContext who,long asset,String note,long rev) {
        return checked(() -> {
            var op=KeepOp.start(who.userId(),clock);
            String next=NoteChange.of(note).value();
            var base=rows.find(who.userId(),asset);
            var k=base.orElseThrow(KeepApiException::missing);
            requireVisible(who,asset,null);
            if (k.rev()!=rev) throw conflict();
            return save(op,new Change(who,asset,base,null,k.queryText(),next,k.keptAt()));
        });
    }

    public void unkeep(DesktopContext who,long asset,long rev) {
        checked(() -> {
            for (int attempt=0;;attempt++) {
                try {
                    write.executeWithoutResult(s -> {
                        if (!caller.lockActive(who)) throw missing();
                        rows.lock(who.userId(),asset).ifPresent(k -> {
                            if (k.rev()!=rev || rows.delete(k.id(),rev)!=1) throw conflict();
                            queue.add(List.of(key(k)));
                        });
                    });
                    break;
                } catch (PessimisticLockingFailureException busy) {
                    if (attempt>0) throw busy;
                }
            }
            quietly(cleaner::wake);
            return null;
        });
    }

    private RecallSearch ownSearch(DesktopContext who,String id) {
        return searches.find(id).filter(s -> s.userId()==who.userId() && id.equals(s.id()))
                .orElseThrow(() -> new KeepApiException(404,"SEARCH_EXPIRED"));
    }

    private long target(DesktopContext who,long asset,RecallSearch search,Optional<Keep> base,OptionalLong rev,boolean plain) {
        if (plain) {
            Long segment=search.segmentOf().get(asset);
            if (segment==null) throw missing();
            requireVisible(who,asset,segment);
            if (rev.isPresent()!=base.isPresent() || (base.isPresent() && rev.getAsLong()!=base.get().rev()))
                throw conflict();
            return segment;
        }
        var match=hits.begin(search.id(),who.userId()).map(KeepHits.Snapshot::hits)
                .flatMap(h -> h.matches().stream().filter(m -> m.assetId()==asset).findFirst())
                .orElseThrow(() -> rev.isPresent()?conflict():missing());
        if (rev.isEmpty()) throw bad();
        if (match.rev()!=rev.getAsLong() || base.filter(k -> k.id()==match.keepId() && k.rev()==match.rev()).isEmpty())
            throw conflict();
        requireVisible(who,asset,match.segmentId());
        return match.segmentId();
    }

    private void requireVisible(DesktopContext who,long asset,Long expected) {
        var segment=visible.readySegments(who.userId(),List.of(asset)).get(asset);
        if (segment==null || expected!=null && !expected.equals(segment)) throw missing();
    }

    private KeepView current(DesktopContext who,long asset,RecallSearch original) {
        try {
            return snapshot.execute(s -> {
                var search=ownSearch(who,original.id());
                Long expected=original.segmentOf().get(asset);
                if (expected==null || !expected.equals(search.segmentOf().get(asset))
                        || !search.rankedAssetIds().contains(asset) || !caller.stillActive(who)) return null;
                requireVisible(who,asset,expected);
                return rows.find(who.userId(),asset).map(KeepView::of).orElse(null);
            });
        } catch (RuntimeException ignored) { return null; }
    }

    private record Change(DesktopContext who,long asset,Optional<Keep> base,Long segment,String query,String note,Instant keptAt) {
        Keep next() {
            return new Keep(base.map(Keep::id).orElseGet(IdWorker::getId),who.userId(),asset,query,note,IdWorker.getId(),keptAt);
        }
        @Override public String toString() { return "Change[asset="+asset+"]"; }
    }

    public static String textOf(String query,String note) { return note==null?query:query+"\n"+note; }
    private KeepRow key(Keep k) { return new KeepRow(k.id(),k.rev()); }

    private KeepView save(KeepOp op,Change change) {
        ops.reserve(op);
        KeepOps.Outcome outcome=ROLLED_BACK;
        try {
            String text=textOf(change.query(),change.note());
            var vector=embedder.embedAll(List.of(text)).getFirst();
            var terms=RecallTerms.of(text);
            for (int attempt=0;;attempt++) {
                var next=change.next();
                var phase=new Phase();
                try {
                    write.executeWithoutResult(s -> {
                        persist(op,change,next);
                        phase.indexStarted=true;
                        if (pg.add(next.id(),next.rev(),next.userId(),terms,vector)!=1) throw retry();
                        phase.committing=true;
                    });
                    outcome=COMMITTED;
                    return KeepView.of(next);
                } catch (RuntimeException failure) {
                    if (phase.committing) {
                        outcome=UNKNOWN;
                        outcome=ops.outcome(op);
                        if (outcome==COMMITTED) return KeepView.of(next);
                        if (outcome!=ROLLED_BACK) throw retry();
                    }
                    if (phase.indexStarted) quietly(() -> write.executeWithoutResult(s -> queue.add(List.of(key(next)))));
                    if (attempt!=0 || !(failure instanceof PessimisticLockingFailureException)) throw failure;
                }
            }
        } finally {
            if (outcome==ROLLED_BACK) quietly(() -> ops.release(op));
            if (outcome==COMMITTED) quietly(cleaner::wake);
        }
    }

    // A failed commit needs an independent receipt read. No compensation on an unknown outcome.
    private static final class Phase {
        boolean indexStarted;
        boolean committing;
    }

    private void persist(KeepOp op,Change c,Keep next) {
        if (!images.lockReadyImage(c.asset()) || !caller.lockActive(c.who())) throw missing();
        requireVisible(c.who(),c.asset(),c.segment());
        var locked=rows.lock(op.userId(),c.asset());
        if (!locked.map(this::key).equals(c.base().map(this::key))) throw conflict();
        if (locked.isEmpty()) {
            try { rows.insert(next); }
            catch (DuplicateKeyException duplicate) { throw conflict(); }
        } else if (rows.update(next.id(),locked.get().rev(),next.queryText(),next.note(),next.keptAt(),next.rev())!=1)
            throw conflict();
        ops.settle(op);
        locked.ifPresent(k -> queue.add(List.of(key(k))));
    }

    private <T> T checked(Supplier<T> operation) {
        try { return operation.get(); }
        catch (KeepApiException failure) { throw failure; }
        catch (RuntimeException failure) {
            log.warn("keep_failed exception={}",failure.getClass().getSimpleName());
            throw retry();
        }
    }

    private void quietly(Runnable action) {
        try { action.run(); }
        catch (RuntimeException failure) { log.warn("keep_followup_failed exception={}",failure.getClass().getSimpleName()); }
    }
}
