package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Understanding;

public interface UnderstandingModel {
    /** @param jpeg 已缩到最长边 1600 的 JPEG 字节 */
    Result understand(byte[] jpeg);
    default Result understandBrief(byte[] jpeg) { throw new UnsupportedOperationException("brief"); }
    default Result understandPdfPage(byte[] jpeg) { return understand(jpeg); }
    record Result(Understanding understanding, String model, String promptVersion, long inputTokens, long outputTokens) { }
    /** 可以重试的失败（超时、429、5xx、输出不是合法 JSON）。code 用于 asset.failCode。 */
    final class RetryableException extends RuntimeException {
        private final String code;
        public RetryableException(String code) { this(code, -1); }
        public RetryableException(String code, long outputTokens) {
            super(code);
            this.code = code;
            this.outputTokens = outputTokens;
        }
        private final long outputTokens;
        public long outputTokens() { return outputTokens; }
        public String code() { return code; }
    }
}
