package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.domain.device.*;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.domain.recall.AssetRepository.DeviceAssetRef;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceAssetDeletionServiceTest {
    final DeviceContext dev = new DeviceContext(7, 9, "pc");
    final DeviceRepository devices = mock(DeviceRepository.class);
    final AssetRepository assets = mock(AssetRepository.class);
    final InMemoryRecallIndex index = spy(new InMemoryRecallIndex());
    final DeviceAssetDeletionService deletion = new DeviceAssetDeletionService(devices, assets, index);
    final List<Long> segments = List.of(11L, 12L);

    private void source(SourceStatus status) {
        when(devices.activeSource(7)).thenReturn(Optional.of(
                new AssetSource(3, 9, 7, "folder", status, 1, Instant.EPOCH, Instant.EPOCH, null)));
    }

    @BeforeEach void setup() {
        source(SourceStatus.ACTIVE);
        when(assets.findDeviceAssetRef(4)).thenReturn(Optional.of(new DeviceAssetRef(4, 3, segments)));
    }

    private void rejected(int status, String code) {
        var error = catchThrowableOfType(DeviceApiException.class, () -> deletion.deleteOne(dev, 4));
        assertThat(error.status().value()).isEqualTo(status);
        assertThat(error.code()).isEqualTo(code);
        if (status == 503) assertThat(error.retryAfterSeconds()).isEqualTo(60L);
    }

    @Test void deletesIndexBeforeRows() {
        deletion.deleteOne(dev, 4);
        var order = inOrder(index, assets);
        order.verify(index).removeSegments(segments);
        order.verify(assets).deleteDeviceAssets(List.of(4L));
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    void indexFailureLeavesRowsAnd503(CapturedOutput log) {
        doThrow(new IllegalStateException("private-marker")).when(index).removeSegments(segments);
        rejected(503, "RETRY_LATER");
        verify(assets, never()).deleteDeviceAssets(any());
        assertThat(log.getAll()).contains("device_asset_delete_failed deviceId=7 assetId=4 stage=index exception=IllegalStateException")
                .doesNotContain("private-marker");
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    void writeFailureIsRetryable(CapturedOutput log) {
        when(assets.deleteDeviceAssets(any())).thenThrow(new IllegalStateException("private-marker"));
        rejected(503, "RETRY_LATER");
        verify(index).removeSegments(segments);
        assertThat(log.getAll()).contains("stage=write").doesNotContain("private-marker");
    }

    @Test void otherSourceAssetIs404() {
        when(assets.findDeviceAssetRef(4)).thenReturn(Optional.of(new DeviceAssetRef(4, 8, segments)));
        rejected(404, "NOT_FOUND");
        verifyNoInteractions(index);
        verify(assets, never()).deleteDeviceAssets(any());
    }

    @Test void missingAssetIs404() {
        when(assets.findDeviceAssetRef(4)).thenReturn(Optional.empty());
        rejected(404, "NOT_FOUND");
        verifyNoInteractions(index);
    }

    @ParameterizedTest @EnumSource(value = SourceStatus.class, names = {"PAUSED", "UNAVAILABLE"})
    void pausedAndUnavailableSourcesCanDelete(SourceStatus status) {
        source(status);
        deletion.deleteOne(dev, 4);
        verify(assets).deleteDeviceAssets(List.of(4L));
    }

    @Test void noActiveSourceIs409() {
        when(devices.activeSource(7)).thenReturn(Optional.empty());
        rejected(409, "SOURCE_NOT_ACTIVE");
        verifyNoInteractions(assets, index);
    }

    @Test void revokedSourceCannotDelete() {
        source(SourceStatus.REVOKED);
        rejected(409, "SOURCE_NOT_ACTIVE");
        verifyNoInteractions(assets, index);
    }
}
