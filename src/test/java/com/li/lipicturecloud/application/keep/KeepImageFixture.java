package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Real asset, device, keep and cleanup tables. The ordinary search index never leaves this process. */
abstract class KeepImageFixture extends KeepDatabaseFixture {
    @Autowired AssetRepository assets;
    @Autowired KeepRepository rows;
    @Autowired DeviceRepository devices;
    @Autowired KeepCleanupQueue queue;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate db;
    @Autowired Clock clock;

    final long owner = IdWorker.getId(), member = IdWorker.getId(), space = IdWorker.getId();
    final String hash = "%064x".formatted(IdWorker.getId());
    final Understanding understanding = new Understanding("", "editor", "blue", "fixture", List.of("one"));
    final RecallIndex ordinary = mock(RecallIndex.class);
    final RecallWorker worker = mock(RecallWorker.class);
    final PictureMapper pictures = mock(PictureMapper.class);
    final Map<Long, Picture> present = new HashMap<>();
    boolean inSpace = true;
    final RecallScopeResolver scopes = user -> new RecallScope(user, inSpace ? List.of(space) : List.of());
    TransactionTemplate tx;
    RecallVisibility visibility;
    KeepAssets visible;
    DefaultRecallAssets enabled;
    DeviceSourceService sources;
    DeviceAssetDeletionService deletion;

    @BeforeEach void prepareImages() {
        tx = new TransactionTemplate(manager);
        when(pictures.selectByIds(anyCollection())).thenAnswer(call -> call.<Collection<Long>>getArgument(0)
                .stream().map(present::get).filter(Objects::nonNull).toList());
        visibility = new RecallVisibility(assets, pictures, null, devices::liveSources);
        visible = new KeepAssets(assets, scopes, visibility);
        enabled = new DefaultRecallAssets(assets, ordinary, worker, clock);
        sources = new DeviceSourceService(devices, clock);
        deletion = new DeviceAssetDeletionService(devices, assets, ordinary);
    }

    record Cloud(long picture, long id, long segment) {}
    Cloud cloud() {
        var picture = new Picture();
        picture.setId(IdWorker.getId());
        picture.setSpaceId(space);
        present.put(picture.getId(), picture);
        long id = assets.upsertCloudPending(picture.getId(), space, owner, clock.instant(), 80, 60).assetId();
        return new Cloud(picture.getId(), id, finish(id));
    }

    long finish(long id) {
        var now = clock.instant().plusSeconds(4);
        assertThat(assets.claim(id, "claim", now, now.plusSeconds(50))).isTrue();
        long segment = assets.replaceSegmentIfClaimed(id, "claim", understanding, "stub", "v")
                .orElseThrow().segmentId();
        assertThat(assets.markReady(id, "claim")).isTrue();
        return segment;
    }

    record Local(DeviceContext device, long source, long id, long segment) {}
    Local local() {
        var device = devices.insert(owner, "test", "%064x".formatted(IdWorker.getId()));
        var context = new DeviceContext(device.id(), owner, "test");
        return local(context, devices.createSource(device.id(), owner, "fixture", 2).id());
    }

    Local local(DeviceContext context, long source) {
        var write = assets.createDeviceProcessing(owner, source, hash, "fixture.png", clock.instant(),
                80, 60, understanding, "stub", "v");
        assertThat(assets.markDeviceReady(write.assetId())).isTrue();
        return new Local(context, source, write.assetId(), write.segmentId());
    }

    Keep save(long user, long asset) {
        var keep = new Keep(IdWorker.getId(), user, asset, "original", "purpose", IdWorker.getId(),
                clock.instant().truncatedTo(ChronoUnit.SECONDS));
        rows.insert(keep);
        return keep;
    }

    // Include a second owner's row even for a device asset to check cleanup does not filter by user.
    List<Keep> both(long asset) { return List.of(save(owner, asset), save(member, asset)); }

    int queued(Keep keep) {
        return db.queryForObject("SELECT COUNT(*) FROM keep_cleanup WHERE keepId=? AND rev=?",
                Integer.class, keep.id(), keep.rev());
    }
    void cleared(List<Keep> all) {
        for (var keep : all) {
            assertThat(rows.find(keep.userId(), keep.assetId())).isEmpty();
            assertThat(queued(keep)).isOne();
        }
    }
    void unchanged(List<Keep> all) {
        for (var keep : all) {
            assertThat(rows.find(keep.userId(), keep.assetId())).contains(keep);
            assertThat(queued(keep)).isZero();
        }
    }
}
