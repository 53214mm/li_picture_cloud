package com.li.lipicturecloud.application.workspace;

import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.manager.auth.AuthorizationManager;
import com.li.lipicturecloud.manager.auth.model.AuthorizationSubject;
import com.li.lipicturecloud.manager.auth.model.SpaceAuthorizationResource;
import com.li.lipicturecloud.mapper.WorkspaceSummaryMapper;
import com.li.lipicturecloud.mapper.WorkspaceSummaryMapper.Access;
import com.li.lipicturecloud.mapper.WorkspaceSummaryMapper.Classification;
import com.li.lipicturecloud.mapper.WorkspaceSummaryMapper.Total;
import com.li.lipicturecloud.model.enums.SpaceRoleEnum;
import com.li.lipicturecloud.model.enums.SpaceTypeEnum;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.li.lipicturecloud.manager.auth.model.SpaceUserPermissionConstant.PICTURE_UPLOAD;
import static com.li.lipicturecloud.manager.auth.model.SpaceUserPermissionConstant.PICTURE_VIEW;

@Service
public class WorkspaceSummaryService {
    private static final Logger log = LoggerFactory.getLogger(WorkspaceSummaryService.class);
    private static final int BATCH = 200;

    private final WorkspaceSummaryMapper mapper;
    private final AuthorizationManager authorization;
    private final WorkspacePictureRouting routing;
    private final RecallProperties recall;

    public WorkspaceSummaryService(WorkspaceSummaryMapper mapper, AuthorizationManager authorization,
                                   WorkspacePictureRouting routing, RecallProperties recall) {
        this.mapper = mapper;
        this.authorization = authorization;
        this.routing = routing;
        this.recall = recall;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public WorkspaceSummary summarize(AuthorizationSubject subject) {
        Map<Long, Visible> visible;
        try {
            visible = readableSpaces(subject);
        } catch (RuntimeException error) {
            warn("scope", error);
            return new WorkspaceSummary(false, recall.enabled(), List.of());
        }
        if (visible.isEmpty()) return new WorkspaceSummary(true, recall.enabled(), List.of());

        var ids = List.copyOf(visible.keySet());
        Map<Long, Counts> pictures = new HashMap<>();
        try {
            int groups = routing.groupCount();
            if (groups < 1) throw new IllegalStateException("Missing picture shards");
            // 动态算法只用集合首项。先按同一物理片归组，再限制每次 IN 的长度。
            var shards = ids.stream().collect(Collectors.groupingBy(id -> Math.floorMod(id, groups)));
            for (var shard : shards.values()) {
                readBatches(shard, mapper::countPictures, mapper::classifyPictures, pictures);
            }
        } catch (RuntimeException error) {
            warn("routing", error);
        }
        Map<Long, Counts> documents = new HashMap<>();
        readBatches(ids, mapper::countDocuments, mapper::classifyDocuments, documents);
        var rows = ids.stream().map(id -> visible.get(id).row(id, pictures.get(id), documents.get(id))).toList();
        return new WorkspaceSummary(rows.stream().allMatch(row -> row.originals() != null), recall.enabled(), rows);
    }

    private Map<Long, Visible> readableSpaces(AuthorizationSubject subject) {
        var candidates = new LinkedHashMap<Long, Access>();
        for (Access row : mapper.owned(subject.userId())) {
            if (!subject.userId().equals(row.ownerId())) throw new IllegalStateException("Unexpected owner");
            addCandidate(candidates, row);
        }
        for (Access row : mapper.joined(subject.userId())) {
            if (row.spaceType() != SpaceTypeEnum.TEAM.getValue() || SpaceRoleEnum.getEnumByValue(row.memberRole()) == null)
                throw new IllegalStateException("Invalid membership");
            addCandidate(candidates, row);
        }
        var result = new LinkedHashMap<Long, Visible>();
        for (Access row : candidates.values()) {
            var resource = switch (SpaceTypeEnum.getEnumByValue(row.spaceType())) {
                case PRIVATE -> SpaceAuthorizationResource.privateSpace(row.ownerId());
                case TEAM -> SpaceAuthorizationResource.teamSpace(row.memberRole());
                case null -> throw new IllegalStateException("Unknown space type");
            };
            var permissions = authorization.getPermissions(subject, resource);
            if (permissions.contains(PICTURE_VIEW)) {
                String group = subject.userId().equals(row.ownerId()) ? "owned" : "joined";
                result.put(row.spaceId(), new Visible(group, permissions.contains(PICTURE_UPLOAD)));
            }
        }
        return result;
    }

    private static void addCandidate(Map<Long, Access> candidates, Access row) {
        if (row.spaceId() == null || row.spaceId() <= 0 || row.ownerId() == null || row.ownerId() <= 0)
            throw new IllegalStateException("Invalid space");
        Access previous = candidates.putIfAbsent(row.spaceId(), row);
        if (previous != null && !previous.equals(row)) throw new IllegalStateException("Conflicting space roles");
    }

    // 只有一次完整的 GROUP BY 返回后，缺少该空间的行才代表这一类原件为零。
    private void readBatches(List<Long> ids, Function<List<Long>, List<Total>> count,
                             Function<List<Long>, List<Classification>> classify, Map<Long, Counts> target) {
        for (int start = 0; start < ids.size(); start += BATCH) {
            var batch = ids.subList(start, Math.min(start + BATCH, ids.size()));
            var allowed = Set.copyOf(batch);
            Map<Long, Total> totals;
            try {
                totals = count.apply(batch).stream().collect(Collectors.toMap(Total::spaceId, Function.identity()));
                if (!allowed.containsAll(totals.keySet()) || totals.values().stream().anyMatch(t -> t.originals() < 0))
                    throw new IllegalStateException("Invalid original counts");
            } catch (RuntimeException error) {
                warn("originals", error);
                continue;
            }
            var states = totals.isEmpty() ? Map.<Long, Classification>of() : classifications(batch, allowed, classify);
            boolean inconsistent = false;
            for (long id : batch) {
                long originals = totals.containsKey(id) ? totals.get(id).originals() : 0;
                Classification state = states.get(id);
                if (originals == 0 && state == null) state = new Classification(id, 0, 0, 0, 0);
                if (originals > Integer.MAX_VALUE) continue;
                if (!valid(state, originals)) {
                    inconsistent = true;
                    state = null;
                }
                target.put(id, new Counts(originals, state));
            }
            if (inconsistent) log.warn("Workspace classification incomplete for a batch");
        }
    }

    private static Map<Long, Classification> classifications(List<Long> batch, Set<Long> allowed,
            Function<List<Long>, List<Classification>> classify) {
        try {
            var states = classify.apply(batch).stream()
                    .collect(Collectors.toMap(Classification::spaceId, Function.identity()));
            if (!allowed.containsAll(states.keySet())) throw new IllegalStateException("Unexpected classification");
            return states;
        } catch (RuntimeException error) {
            warn("classification", error);
            return Map.of();
        }
    }

    private static boolean valid(Classification state, long originals) {
        return state != null && state.originals() == originals && state.ready() >= 0 && state.preparing() >= 0
                && state.failed() >= 0 && state.ready() <= originals && state.preparing() <= originals - state.ready()
                && state.failed() <= originals - state.ready() - state.preparing();
    }

    private static void warn(String stage, RuntimeException error) {
        log.warn("Workspace summary unavailable at {} ({})", stage, error.getClass().getSimpleName());
    }

    private record Counts(long originals, Classification state) {}

    private record Visible(String group, boolean canUpload) {
        WorkspaceSummary.Space row(Long id, Counts image, Counts document) {
            Integer originals = image == null || document == null || image.originals + document.originals > Integer.MAX_VALUE
                    ? null : (int) (image.originals + document.originals);
            if (originals == null || image.state == null || document.state == null) {
                return new WorkspaceSummary.Space(id.toString(), group, canUpload, originals, null, null, null, null);
            }
            int ready = (int) (image.state.ready() + document.state.ready());
            int preparing = (int) (image.state.preparing() + document.state.preparing());
            int failed = (int) (image.state.failed() + document.state.failed());
            return new WorkspaceSummary.Space(id.toString(), group, canUpload, originals,
                    ready, preparing, failed, originals - ready - preparing - failed);
        }
    }
}
