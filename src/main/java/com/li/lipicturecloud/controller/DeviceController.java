package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.device.DeviceContext;
import com.li.lipicturecloud.application.device.DeviceAssetIngestService;
import com.li.lipicturecloud.application.device.DeviceAssetDeletionService;
import com.li.lipicturecloud.application.device.DeviceAssetUpload;
import com.li.lipicturecloud.application.device.DeviceUploadValidator;
import com.li.lipicturecloud.application.device.IngestResult;
import java.util.List;
import java.util.Map;
import com.li.lipicturecloud.application.device.DeviceSourceService;
import com.li.lipicturecloud.domain.device.DeviceRepository.SourceSummary;
import lombok.RequiredArgsConstructor;
import com.li.lipicturecloud.common.BaseResponse;
import com.li.lipicturecloud.common.ResultUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
public class DeviceController {
    private final DeviceSourceService sources;
    private final DeviceAssetIngestService ingest;
    private final DeviceAssetDeletionService deletion;

    @DeleteMapping("/device/assets/{assetId}")
    public ResponseEntity<Void> deleteAsset(@RequestAttribute(DeviceContext.ATTR) DeviceContext device,
                                            @PathVariable long assetId) {
        deletion.deleteOne(device, assetId);
        return ResponseEntity.noContent().build();
    }

    public record Lookup(List<String> hashes) {}
    public record LookupResult(Map<String, Long> found) {}

    @PostMapping(value = "/device/assets", produces = "application/json")
    public BaseResponse<IngestResult> upload(@RequestBody DeviceAssetUpload body,
            @RequestAttribute(DeviceContext.ATTR) DeviceContext device) {
        return ResultUtils.success(ingest.ingest(device, body));
    }

    @PostMapping(value = "/device/assets/lookup", produces = "application/json")
    public BaseResponse<LookupResult> lookup(@RequestBody Lookup body,
            @RequestAttribute(DeviceContext.ATTR) DeviceContext device) {
        DeviceUploadValidator.validateHashes(body.hashes());
        return ResultUtils.success(new LookupResult(ingest.lookup(device, body.hashes())));
    }

    public record Me(long deviceId, String deviceName, long boundUserId, SourceSummary source) {}
    public record Authorize(String folderPath, Integer fileCount) {
        @Override public String toString() { return "Authorize[redacted]"; }
    }
    public record ChangeStatus(String status) {}

    @GetMapping(value = "/device/me", produces = "application/json")
    public BaseResponse<Me> me(@RequestAttribute(DeviceContext.ATTR) DeviceContext context) {
        return ResultUtils.success(new Me(context.deviceId(), context.deviceName(), context.userId(), sources.current(context)));
    }

    @PutMapping(value = "/device/source", produces = "application/json")
    public BaseResponse<DeviceSourceService.Authorization> authorize(
            @RequestAttribute(DeviceContext.ATTR) DeviceContext context, @RequestBody Authorize request) {
        return ResultUtils.success(sources.authorize(context, request.folderPath(), request.fileCount()));
    }

    @PatchMapping("/device/source")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeStatus(@RequestAttribute(DeviceContext.ATTR) DeviceContext context, @RequestBody ChangeStatus request) {
        sources.changeStatus(context, request.status());
    }

    @DeleteMapping("/device/source")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@RequestAttribute(DeviceContext.ATTR) DeviceContext context) {
        sources.revoke(context).ifPresent(deletion::purgeAfterRevocation);
    }
}
