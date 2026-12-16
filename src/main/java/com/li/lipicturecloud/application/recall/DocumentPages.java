package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Asset;
import com.li.lipicturecloud.infrastructure.document.PdfPageReader;

/** DocumentUnderstandingService 的输入：给定素材，逐页回调。生产实现 = DocumentFiles.download + PdfPageReader.read + 删临时文件。 */
public interface DocumentPages {
    boolean read(Asset asset, PdfPageReader.PageSink sink);   // 文档已删除抛 RecallImageSource.GoneException
}
