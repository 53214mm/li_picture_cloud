package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.application.recall.AfterCommit;
import com.li.lipicturecloud.domain.keep.KeepRepository;
import com.li.lipicturecloud.domain.recall.AssetContentListener;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Collection;

@Slf4j
@RequiredArgsConstructor
public class KeepCascade implements AssetContentListener {
    private final KeepRepository keeps;
    private final KeepCleanupQueue queue;
    private final ObjectProvider<KeepCleaner> cleaners;

    @Override
    public void contentGone(Collection<Long> assetIds) {
        var deleted = keeps.deleteByAssets(assetIds);
        if (deleted.isEmpty()) return;
        queue.add(deleted);
        // The queue is durable. Failure to wake a worker must not turn a committed delete into an error.
        AfterCommit.run(() -> {
            try {
                cleaners.ifAvailable(KeepCleaner::wake);
            } catch (RuntimeException failure) {
                log.warn("keep_cleanup_wake_failed exception={}", failure.getClass().getSimpleName());
            }
        });
    }
}
