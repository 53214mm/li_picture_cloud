package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Asset;
import com.li.lipicturecloud.infrastructure.document.TextDocument;

/** 读文本文档上传时保存的块列表（需求038 D-04）。文档已删除或换了空间时抛 RecallImageSource.GoneException。 */
@FunctionalInterface
public interface TextDocumentSource {
    TextDocument load(Asset asset);
}
