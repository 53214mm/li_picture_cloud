package com.li.lipicturecloud.application.document;

/** 整理失败代码 → 给用户看的原因（需求038 D-19）。只返回固定文案，不回传异常、密钥、对象键或内部路径。 */
public final class DocumentFailures {
    private DocumentFailures() { }

    public static String message(String code) {
        return switch (code == null ? "" : code) {
            case "SOURCE_ERROR", "STOPPED" -> "读取文档内容时出错，可以稍后重试";
            case "NO_CONTENT" -> "文档里没有可用于找回的正文";
            case "UNREADABLE_IMAGE" -> "页面图像无法识别";
            case "INDEX_ERROR" -> "写入找回索引时出错，可以稍后重试";
            default -> "整理时出错，可以稍后重试";
        };
    }
}
