package com.li.lipicturecloud.domain.keep;

import java.time.Instant;
import java.util.*;

public interface KeepRepository {
    Optional<Keep> find(long userId, long assetId);
    List<Keep> findByIds(long userId, Collection<Long> ids);
    Optional<Keep> lock(long userId, long assetId);
    Optional<Long> lockRev(long keepId);
    void insert(Keep keep);
    int update(long id, long expectedRev, String queryText, String note, Instant keptAt, long newRev);
    int delete(long id, long expectedRev);
    List<KeepRow> deleteByAssets(Collection<Long> assetIds);
    Map<Long, Long> revs(Collection<Long> ids);
    List<Keep> page(long afterId, int limit);
    List<Keep> withoutAsset(int limit);
}
