package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.RecallImageSource;
import com.li.lipicturecloud.application.recall.UnderstandingModel.RetryableException;
import com.li.lipicturecloud.domain.recall.Asset;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.qcloud.cos.exception.CosClientException;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectInputStream;

import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.Objects;

public class CosRecallImageSource implements RecallImageSource {
    static final String RULE = "imageMogr2/auto-orient/thumbnail/1600x1600>/format/jpg/quality/88";
    private static final int LIMIT = 4 * 1024 * 1024;
    private final PictureMapper pictures;
    private final CosManager cos;
    private final URI host;

    public CosRecallImageSource(PictureMapper pictures, CosManager cos, URI host) {
        this.pictures = pictures;
        this.cos = cos;
        this.host = host;
    }

    @Override
    public byte[] load(Asset asset) {
        var picture = pictures.selectById(asset.pictureId());
        if (picture == null || Objects.equals(1, picture.getIsDelete()) ||
                !Objects.equals(asset.spaceId(), picture.getSpaceId())) throw new GoneException();
        String key = objectKey(picture.getOriginalUrl());
        if (key == null) key = objectKey(picture.getUrl());
        if (key == null) throw new RetryableException("IMAGE_UNAVAILABLE");
        try (COSObject object = cos.getObjectWithImageProcess(key, RULE);
             COSObjectInputStream stream = object.getObjectContent()) {
            byte[] data = stream.readNBytes(LIMIT + 1);
            if (data.length > LIMIT) {
                stream.abort();
                throw new RetryableException("IMAGE_TOO_LARGE");
            }
            if (data.length < 2 || data[0] != (byte) 0xff || data[1] != (byte) 0xd8)
                throw new RetryableException("IMAGE_NOT_JPEG");
            return data;
        } catch (IOException | CosClientException e) {
            throw new RetryableException("IMAGE_UNAVAILABLE");
        }
    }

    private String objectKey(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url);
            if (uri.getHost() == null || !uri.getHost().equalsIgnoreCase(host.getHost())
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getRawQuery() != null) return null;
            String path = uri.getPath();
            if (path == null || !path.startsWith("/")) return null;
            String key = path.substring(1);
            if (Arrays.stream(key.split("/", -1)).anyMatch(p -> p.isEmpty() || p.equals(".") || p.equals(".."))) return null;
            return key;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
