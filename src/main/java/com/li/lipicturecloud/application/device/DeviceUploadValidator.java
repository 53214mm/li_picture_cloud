package com.li.lipicturecloud.application.device;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.regex.Pattern;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

public final class DeviceUploadValidator {
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private DeviceUploadValidator() {}

    public static void validateHashes(Collection<String> hashes) {
        if (hashes == null || hashes.size() > 500 || hashes.stream().anyMatch(h -> !validHash(h))) throw bad();
    }

    static DeviceAssetUpload validate(DeviceAssetUpload in, Instant now, int maxBodyBytes) {
        if (in == null || !validHash(in.contentHash()) || in.fileName() == null
                || in.width() < 1 || in.width() > 100_000 || in.height() < 1 || in.height() > 100_000
                || in.capturedAt() == null || in.capturedAt().isAfter(now.plus(1, ChronoUnit.DAYS))) throw bad();
        String path = in.fileName();
        String name = path.substring(1 + Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'))).strip();
        if (name.isEmpty() || name.codePointCount(0,name.length()) > 255) throw bad();
        byte[] jpeg = in.image();
        if (jpeg == null || jpeg.length < 2 || jpeg.length > maxBodyBytes * 3L / 4
                || jpeg[0] != (byte)0xff || jpeg[1] != (byte)0xd8) throw bad();
        return new DeviceAssetUpload(in.contentHash(), name, in.capturedAt(), in.width(), in.height(), in.ocrText(), jpeg);
    }

    private static boolean validHash(String hash) {
        return hash != null && HASH.matcher(hash).matches();
    }

    private static DeviceApiException bad() { return new DeviceApiException(BAD_REQUEST,"BAD_UPLOAD"); }
}
