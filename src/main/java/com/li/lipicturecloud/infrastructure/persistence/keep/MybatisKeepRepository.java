package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.mapper.KeepMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class MybatisKeepRepository implements KeepRepository {
    private static final int BATCH = 500;
    private final KeepMapper mapper;

    @Override public Optional<Keep> find(long userId, long assetId) { return mapper.find(userId, assetId); }
    @Override public List<Keep> findByIds(long userId, Collection<Long> ids) {
        return ids.isEmpty() ? List.of() : mapper.findByIds(userId, ids);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Keep> lock(long userId, long assetId) { return mapper.lock(userId, assetId); }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> lockRev(long keepId) { return mapper.lockRev(keepId); }

    @Override public void insert(Keep keep) {
        if (mapper.insert(keep) != 1) throw new IllegalStateException("Keep insert count mismatch");
    }

    @Override
    public int update(long id, long expectedRev, String queryText, String note, Instant keptAt, long newRev) {
        return mapper.update(id, expectedRev, queryText, note, keptAt, newRev);
    }

    @Override public int delete(long id, long expectedRev) { return mapper.delete(id, expectedRev); }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<KeepRow> deleteByAssets(Collection<Long> assetIds) {
        List<Long> ids = assetIds.stream().distinct().sorted().toList();
        List<KeepRow> deleted = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += BATCH) {
            var rows = mapper.lockByAssets(ids.subList(i, Math.min(i + BATCH, ids.size())));
            // Only delete the locked keys. A new selection can never be swept in by a second asset filter.
            for (int j = 0; j < rows.size(); j += BATCH) {
                var keys = rows.subList(j, Math.min(j + BATCH, rows.size()));
                if (mapper.deleteLocked(keys) != keys.size()) throw new IllegalStateException("Keep delete count mismatch");
            }
            deleted.addAll(rows);
        }
        return deleted;
    }

    @Override public Map<Long, Long> revs(Collection<Long> ids) {
        return ids.isEmpty() ? Map.of() : mapper.revs(ids).stream().collect(Collectors.toMap(KeepRow::keepId, KeepRow::rev));
    }
    @Override public List<Keep> page(long afterId, int limit) {
        return limit <= 0 ? List.of() : mapper.page(afterId, limit);
    }
    @Override public List<Keep> withoutAsset(int limit) {
        return limit <= 0 ? List.of() : mapper.withoutAsset(limit);
    }
}
