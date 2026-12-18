package com.li.lipicturecloud.config;

import com.li.lipicturecloud.application.document.DocumentContents;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.mapper.DocumentMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.Objects;

/** 需求038：文本文档整理的装配，单独成类，不扩大与桌面线共用的 RecallConfiguration。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.recall.enabled", havingValue = "true")
public class TextDocumentRecallConfiguration {
    @Bean TextDocumentSource textDocumentSource(DocumentMapper mapper, CosManager cos, DocumentContents contents) {
        return source(mapper, cos, contents);
    }

    /** 只有文档行不在或已换空间才算「已删除」（GoneException → 清理）。文档还在时块文件 404、版本不对、读不出，
     *  都抛普通异常，由整理服务按 SOURCE_ERROR 有限重试，用尽后失败可见（D-19）。 */
    static TextDocumentSource source(DocumentMapper mapper, CosManager cos, DocumentContents contents) {
        return asset -> {
            var doc = mapper.selectById(asset.documentId());
            if (doc == null || !Objects.equals(doc.getSpaceId(), asset.spaceId())) throw new RecallImageSource.GoneException();
            try (var in = cos.getObject(DocumentContents.keyOf(doc.getCosKey())).getObjectContent()) {
                return contents.read(in, doc);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        };
    }

    @Bean TextDocumentIndexService textDocumentIndexService(AssetRepository assets, TextDocumentSource source,
            RecallEmbedder embedder, RecallIndex index, Clock clock) {
        return new TextDocumentIndexService(assets, source, embedder, index, clock, Thread::sleep);
    }
}
