package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.domain.recall.AssetRepository.DeviceAssetRef;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import java.util.stream.LongStream;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceCleanupJobTest {
    final Instant now = Instant.parse("2026-12-17T01:00:00Z");
    final DeviceRepository devices = mock(DeviceRepository.class);
    final AssetRepository assets = mock(AssetRepository.class);
    final DeviceAssetDeletionService deletion = mock(DeviceAssetDeletionService.class);
    final InMemoryRecallIndex index = spy(new InMemoryRecallIndex());
    final DeviceCleanupJob.Segments pg = mock(DeviceCleanupJob.Segments.class);
    final DeviceCleanupJob job = new DeviceCleanupJob(devices, assets, deletion, index, pg, Clock.fixed(now,ZoneOffset.UTC));

    @AfterEach void close() { job.close(); }

    @Test void purgesRevokedSourceLeftovers() {
        when(devices.revokedSourcesWithAssets(20)).thenReturn(List.of(1L,2L));
        when(deletion.purgeSource(1)).thenThrow(new IllegalStateException());
        assertThat(job.runOnce().purgedSources()).isOne();
        verify(deletion).purgeSource(2);
    }

    @Test void removesOnlyProcessingOlderThanOneHour() {
        var cutoff = now.minusSeconds(3600);
        when(assets.staleDeviceProcessing(cutoff,500)).thenReturn(List.of(
                new DeviceAssetRef(1,3,List.of(4L)), new DeviceAssetRef(2,3,List.of(5L))));
        when(assets.deleteStaleDeviceProcessing(eq(1L),eq(cutoff),any())).thenReturn(true);
        assertThat(job.runOnce().staleRemoved()).isOne();
        verify(assets).deleteStaleDeviceProcessing(eq(2L),eq(cutoff),any());
        verify(assets,never()).deleteDeviceAssets(any());
    }

    @Test void deletesPgOrphansButNeverRebuilds() {
        when(pg.page(0,500)).thenReturn(List.of(1L,2L));
        when(assets.existingSegmentIds(List.of(1L,2L))).thenReturn(Set.of(1L));
        when(assets.readyDeviceSegmentIdsAfter(0,500)).thenReturn(List.of(1L,3L));
        when(pg.existing(List.of(1L,3L))).thenReturn(Set.of(1L));
        var result = job.runOnce();
        assertThat(result.pgOrphans()).isOne();
        assertThat(result.missingInPg()).isOne();
        verify(index,only()).removeSegments(List.of(2L));
        verify(assets,never()).deleteDeviceAssets(any());
    }

    @Test void stopsAtLimitsAndContinuesPastTenThousand() {
        when(pg.page(anyLong(),eq(500))).thenAnswer(call -> {
            long after = call.getArgument(0);
            return LongStream.rangeClosed(after+1, Math.min(10001, after+500)).boxed().toList();
        });
        when(assets.existingSegmentIds(any())).thenAnswer(call -> {
            List<Long> ids = call.getArgument(0);
            return ids.contains(10001L) ? Set.of() : Set.copyOf(ids);
        });
        assertThat(job.runOnce().pgOrphans()).isZero();
        verify(pg,times(20)).page(anyLong(),eq(500));
        verify(assets).staleDeviceProcessing(now.minusSeconds(3600),500);
        verify(devices).revokedSourcesWithAssets(20);
        assertThat(job.runOnce().pgOrphans()).isOne();
        verify(index,only()).removeSegments(List.of(10001L));
    }

    @Test void reverseScanContinuesPastTenThousandAndNeverRebuildsMissingRows() {
        when(assets.readyDeviceSegmentIdsAfter(anyLong(),eq(500))).thenAnswer(call -> {
            long after = call.getArgument(0);
            return LongStream.rangeClosed(after+1, Math.min(10001, after+500)).boxed().toList();
        });
        when(pg.existing(anyList())).thenAnswer(call -> {
            List<Long> ids = call.getArgument(0);
            return ids.contains(10001L) ? Set.of() : Set.copyOf(ids);
        });
        assertThat(job.runOnce().missingInPg()).isZero();
        verify(assets,times(20)).readyDeviceSegmentIdsAfter(anyLong(),eq(500));
        assertThat(job.runOnce().missingInPg()).isOne();
        verify(assets).readyDeviceSegmentIdsAfter(10000,500);
        verifyNoInteractions(index);
        verify(assets,never()).deleteDeviceAssets(any());
    }

    @Test void nextRunIsTomorrow0430Shanghai() {
        var at = Instant.parse("2026-12-16T20:30:00Z");
        assertThat(DeviceCleanupJob.nextRun(at.minusSeconds(1))).isEqualTo(at);
        assertThat(DeviceCleanupJob.nextRun(at)).isEqualTo(at.plus(Duration.ofDays(1)));
        assertThat(DeviceCleanupJob.nextRun(now)).isEqualTo(at.plus(Duration.ofDays(1)));
    }
}
