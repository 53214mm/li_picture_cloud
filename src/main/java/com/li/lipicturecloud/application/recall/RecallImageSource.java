package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Asset;

public interface RecallImageSource {
    /** 返回送给模型的 JPEG（最长边 ≤ 1600，质量 88）。图片已被删除或换了空间时抛 GoneException。 */
    byte[] load(Asset asset);
    final class GoneException extends RuntimeException { public GoneException() { super("PICTURE_GONE"); } }
}
