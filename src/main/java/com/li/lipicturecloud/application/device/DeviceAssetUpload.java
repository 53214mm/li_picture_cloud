package com.li.lipicturecloud.application.device;

import java.time.Instant;

public record DeviceAssetUpload(String contentHash, String fileName, Instant capturedAt, int width, int height,
                                String ocrText, byte[] image) {
    @Override public String toString() { return "DeviceAssetUpload[redacted]"; }
}
