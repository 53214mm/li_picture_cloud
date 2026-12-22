package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.domain.keep.KeepRow;
import com.li.lipicturecloud.domain.recall.AssetStatus;
import com.li.lipicturecloud.infrastructure.persistence.recall.MybatisAssetRepository;
import com.li.lipicturecloud.mapper.AssetMapper;
import com.li.lipicturecloud.mapper.AssetSegmentMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class KeepCascadeIntegrationTest extends KeepImageFixture {
    @MockitoBean KeepCleaner cleaner;
    @MockitoSpyBean KeepCleanupQueue cleanup;

    @Test void deviceImageDeleted() {
        var local = local();
        var kept = both(local.id());
        deletion.deleteOne(local.device(), local.id());
        verify(ordinary).removeSegments(List.of(local.segment()));
        assertThat(assets.findById(local.id())).isEmpty();
        cleared(kept);
        verify(cleaner).wake();
    }

    @Test void folderRemoved() {
        var local = local();
        var kept = both(local.id());
        long source = tx.execute(s -> sources.revoke(local.device()).orElseThrow());
        deletion.purgeAfterRevocation(source);
        assertThat(assets.findById(local.id())).isEmpty();
        cleared(kept);
    }

    @Test void deviceRemoved() {
        var local = local();
        var kept = both(local.id());
        var ids = tx.execute(s -> sources.removeDevice(owner, local.device().deviceId()).orElseThrow());
        ids.forEach(deletion::purgeAfterRevocation);
        assertThat(assets.findById(local.id())).isEmpty();
        cleared(kept);
    }

    @Test void cloudPictureDeleted() {
        var cloud = cloud();
        var kept = both(cloud.id());
        tx.executeWithoutResult(s -> {
            enabled.pictureRemoved(cloud.picture());
            cleared(kept);
            verifyNoInteractions(cleaner);
        });
        assertThat(assets.findById(cloud.id()).orElseThrow().status()).isEqualTo(AssetStatus.DELETING);
        enabled.pictureRemoved(cloud.picture());
        assertThat(assets.deleteIfDeleting(cloud.id())).isTrue();
        cleared(kept);
        verify(cleaner).wake();
    }

    @Test void spaceDeleted() {
        var first = both(cloud().id());
        var second = both(cloud().id());
        var device = both(local().id());
        enabled.spaceRemoved(space);
        cleared(first);
        cleared(second);
        unchanged(device);
        verify(cleaner).wake();
    }

    @Test void pictureDeleteRollbackKeepsKeeps() {
        var cloud = cloud();
        var kept = both(cloud.id());
        tx.executeWithoutResult(s -> {
            enabled.pictureRemoved(cloud.picture());
            cleared(kept);
            s.setRollbackOnly();
        });
        unchanged(kept);
        assertThat(assets.findById(cloud.id()).orElseThrow().status()).isEqualTo(AssetStatus.READY);
        verifyNoInteractions(cleaner, worker);
    }

    @Test void cleanupWriteFailureRollsBackTheWholeDelete() {
        var cloud = cloud();
        var kept = both(cloud.id());
        // Set up the fault on the spy. The delete itself must still go through the MANDATORY proxy.
        KeepCleanupQueue target = AopTestUtils.getUltimateTargetObject(cleanup);
        doThrow(new IllegalStateException("queue down")).when(target).add(any());
        assertThatThrownBy(() -> enabled.pictureRemoved(cloud.picture()))
                .isInstanceOf(IllegalStateException.class).hasMessage("queue down");
        unchanged(kept);
        assertThat(assets.findById(cloud.id()).orElseThrow().status()).isEqualTo(AssetStatus.READY);
        verifyNoInteractions(cleaner, worker);
    }

    @Test void backgroundSourceLossQueuesOnlyAfterIndexDelete() {
        long id = assets.upsertCloudPending(IdWorker.getId(), space, owner, clock.instant(), 80, 60).assetId();
        var kept = both(id);
        var now = clock.instant().plusSeconds(4);
        assertThat(assets.claim(id, "claim", now, now.plusSeconds(50))).isTrue();
        assertThat(assets.markDeletingIfClaimed(id, "claim")).isTrue();
        assertThatThrownBy(() -> assets.deleteIfDeleting(id, () -> { throw new IllegalStateException(); }))
                .isInstanceOf(IllegalStateException.class);
        unchanged(kept);
        assertThat(assets.deleteIfDeleting(id)).isTrue();
        cleared(kept);
    }

    @Test void keepIndexDownCloudDeleteStillSucceeds() {
        var cloud = cloud();
        var keep = save(owner, cloud.id());
        var pg = mock(KeepIndex.class);
        when(pg.remove(keep.id(), keep.rev())).thenThrow(new IllegalStateException());
        enabled.pictureRemoved(cloud.picture());
        cleared(List.of(keep));
        try (var retry = new KeepCleaner(rows, queue, pg, manager, java.time.Clock.offset(clock, Duration.ofSeconds(5)))) {
            retry.runOnce();
        }
        verify(pg).remove(keep.id(), keep.rev());
        assertThat(queue.attempts(new KeepRow(keep.id(), keep.rev()))).isOne();
        cleared(List.of(keep));
    }

    @Test void failedWakeDoesNotUndoCommittedDelete() {
        var cloud = cloud();
        var kept = both(cloud.id());
        doThrow(new IllegalStateException()).when(cleaner).wake();
        enabled.pictureRemoved(cloud.picture());
        cleared(kept);
        verify(worker).nudge();
    }

    @Test void segmentIndexDownDeviceDeleteIs503AndKeepsAll() {
        var local = local();
        var kept = both(local.id());
        doThrow(new IllegalStateException()).when(ordinary).removeSegments(any());
        assertThatThrownBy(() -> deletion.deleteOne(local.device(), local.id()))
                .isInstanceOfSatisfying(DeviceApiException.class, e -> assertThat(e.status().value()).isEqualTo(503));
        assertThat(visible.readySegments(owner, List.of(local.id()))).containsEntry(local.id(), local.segment());
        unchanged(kept);
        verifyNoInteractions(cleaner);
    }

    @Test void revokedBeforePurgeIsHidden() {
        var local = local();
        var kept = both(local.id());
        var ids = List.of(local.id());
        for (String status : List.of("PAUSED", "UNAVAILABLE", "ACTIVE")) {
            tx.executeWithoutResult(s -> sources.changeStatus(local.device(), status));
            assertThat(visible.readySegments(owner, ids)).containsEntry(local.id(), local.segment());
            unchanged(kept);
        }
        tx.executeWithoutResult(s -> sources.revoke(local.device()).orElseThrow());
        assertThat(visible.readySegments(owner, ids)).isEmpty();
        unchanged(kept);
    }

    @Test void purgeResumesAfterPgRecovers() {
        var local = local();
        var kept = both(local.id());
        tx.executeWithoutResult(s -> sources.removeDevice(owner, local.device().deviceId()).orElseThrow());
        doThrow(new IllegalStateException()).doNothing().when(ordinary).removeSegments(List.of(local.segment()));
        deletion.purgeAfterRevocation(local.source());
        unchanged(kept);
        assertThat(visible.readySegments(owner, List.of(local.id()))).isEmpty();
        try (var job = new DeviceCleanupJob(devices, assets, deletion, ordinary, mock(DeviceCleanupJob.Segments.class), clock)) {
            ReflectionTestUtils.invokeMethod(job, "runOnce");
        }
        assertThat(assets.findById(local.id())).isEmpty();
        cleared(kept);
    }

    @Test void otherSourcesUntouched() {
        var target = local();
        var kept = both(target.id());
        var other = both(local().id());
        var cloud = cloud();
        var independent = both(cloud.id());
        assertThat(assets.deleteDeviceAssets(List.of(target.id(), cloud.id()))).isOne();
        cleared(kept);
        unchanged(other);
        unchanged(independent);
        assertThat(assets.deleteDeviceAssets(List.of(target.id(), cloud.id()))).isZero();
        verify(cleaner).wake();
    }

    @Test void secondCopyKeepsKeep() {
        var local = local();
        var kept = both(local.id());
        // Only hashes, never local paths, cross the desktop boundary. No delete until the last copy vanishes.
        assertThat(assets.readyDeviceAssetsByHashes(local.source(), List.of(hash, hash))).containsEntry(hash, local.id());
        assertThat(assets.readyDeviceAssetsByHashes(local.source(), List.of(hash))).containsEntry(hash, local.id());
        unchanged(kept);
        verifyNoInteractions(cleaner);
    }

    @Test void restoredFileHasNoOldKeep() {
        var first = local();
        var kept = both(first.id());
        deletion.deleteOne(first.device(), first.id());
        var restored = local(first.device(), first.source());
        assertThat(restored.id()).isNotEqualTo(first.id());
        assertThat(rows.find(owner, restored.id())).isEmpty();
        cleared(kept);
    }

    @Test void leavingSpaceHidesThenReturns() {
        var cloud = cloud();
        var kept = both(cloud.id());
        var ids = List.of(cloud.id());
        assertThat(visible.readySegments(member, ids)).containsEntry(cloud.id(), cloud.segment());
        inSpace = false;
        assertThat(visible.readySegments(member, ids)).isEmpty();
        unchanged(kept);
        inSpace = true;
        assertThat(visible.readySegments(member, ids)).containsEntry(cloud.id(), cloud.segment());
    }

    @Test void noListenerBehavesAsBefore(@Autowired AssetMapper mapper, @Autowired AssetSegmentMapper segments,
                                         @Autowired ObjectMapper json) {
        var old = new MybatisAssetRepository(mapper, segments, json, clock);
        var cloud = cloud();
        var kept = both(cloud.id());
        tx.executeWithoutResult(s -> old.markDeletingByPicture(cloud.picture()));
        assertThat(old.findById(cloud.id()).orElseThrow().status()).isEqualTo(AssetStatus.DELETING);
        unchanged(kept);
        verifyNoInteractions(cleaner);
    }
}
