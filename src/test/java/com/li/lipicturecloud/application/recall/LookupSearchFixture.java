package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.application.keep.KeepHits;
import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.time.Clock;
import java.time.Duration;
import java.util.*;

import static org.mockito.Mockito.*;

/** The real Spring interceptor uses the service's own transaction annotations with either H2 or MySQL. */
public final class LookupSearchFixture {
    public final RecallSearchStore sessions = new InMemoryRecallSearchStore();
    public final RecallEmbedder embedder = mock(RecallEmbedder.class);
    public final RecallQuota quota = mock(RecallQuota.class);
    public final RecallIndex ordinary = mock(RecallIndex.class);
    public final RecallSearchService service;

    public LookupSearchFixture(AssetRepository assets, RecallScopeResolver scopes, RecallVisibility visibility,
                               KeepLookup lookup, Clock clock, PlatformTransactionManager tx, float[] vector) {
        var config = mock(RecallProperties.class);
        when(config.intentTimeout()).thenReturn(Duration.ofSeconds(5));
        when(config.judgeTimeout()).thenReturn(Duration.ofSeconds(5));
        when(config.judgeBatchSize()).thenReturn(20);
        when(config.manyPageSize()).thenReturn(10);
        when(quota.forCurrentDay()).thenReturn(quota);
        when(quota.tryAcquire(any(), anyLong())).thenReturn(true);
        when(embedder.embedAll(any())).thenReturn(List.of(vector));
        IntentModel intent = q -> new IntentModel.Result(IntentModel.Intent.ONE, "stub", 1, 1);
        PickModel picker = (q, candidates) -> new PickModel.Result(
                List.of(new PickModel.Pick(1, "ordinary")), null, "stub", 1, 1);
        var target = new RecallSearchService(scopes, assets, ordinary, visibility, quota, embedder,
                picker, sessions, mock(ModelUsageService.class), clock,
                Runnable::run, Duration.ofSeconds(5), "stub", intent, mock(RecallJudgeRunner.class),
                Runnable::run, Runnable::run, config);
        target.setKeepLookup(lookup);
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(tx);
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(interceptor);
        service = (RecallSearchService) proxy.getProxy();
    }

    public static class Cache implements KeepHits {
        private final Map<String, Snapshot> saved = new HashMap<>();

        public synchronized Optional<Snapshot> begin(String searchId, long userId) {
            var read = saved.getOrDefault(searchId, new Snapshot(0, 0, false, null));
            return read.hits() == null || read.hits().userId() == userId ? Optional.of(read) : Optional.empty();
        }

        public synchronized boolean save(Hits data, Snapshot seen) {
            var current = begin(data.searchId(), data.userId()).orElseThrow();
            if (seen.generation() != current.generation() || seen.revision() != current.revision()) return false;
            saved.put(data.searchId(), new Snapshot(seen.generation(), seen.revision() + 1, false, data));
            return true;
        }

        public synchronized void markStale(String id) {
            var current = saved.getOrDefault(id, new Snapshot(0, 0, false, null));
            saved.put(id, new Snapshot(current.generation() + 1, current.revision(), true, current.hits()));
        }
    }
}
