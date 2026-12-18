package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.document.TextDocument;
import lombok.extern.slf4j.Slf4j;
import java.time.Clock;
import java.util.List;

/** 文本文档整理（需求038 D-07、D-12）：读块列表 → 按标题切段 → 只算向量 → 发布。
 *  不依赖理解模型、理解额度和用量记录（构造参数里就没有），从结构上保证验收 4「理解额度不扣次」。 */
@Slf4j
public class TextDocumentIndexService {
    private final AssetRepository assets;
    private final TextDocumentSource source;
    private final SegmentPublisher publisher;

    public TextDocumentIndexService(AssetRepository assets, TextDocumentSource source, RecallEmbedder embedder,
                                    RecallIndex index, Clock clock, DocumentUnderstandingService.Sleeper sleeper) {
        this.assets = assets;
        this.source = source;
        this.publisher = new SegmentPublisher(assets, embedder, index, clock, sleeper, "doc");
    }

    public void process(long id, String token) {
        Asset a = assets.findById(id).orElse(null);
        if (a == null || a.kind() != AssetKind.TEXT || a.status() != AssetStatus.PROCESSING || !token.equals(a.claimToken())) return;
        long started = System.nanoTime();
        TextDocument document;
        List<AssetRepository.SegmentDraft> drafts;
        List<String> descriptions;
        try {
            document = source.load(a);
            drafts = TextChunks.drafts(document.blocks());
            if (drafts.size() > TextChunks.MAX_SECTIONS) throw new IllegalStateException("invalid section count");
            descriptions = drafts.stream().map(d -> TextDocuments.describe(a.fileName(), d.understanding())).toList();
        } catch (RecallImageSource.GoneException gone) {
            assets.markDeletingIfClaimed(id, token);
            return;
        } catch (RuntimeException failure) {
            log.warn("doc_source_failed assetId={} error={}", id, failure.getClass().getSimpleName());
            publisher.retry(a, token, "SOURCE_ERROR");
            return;
        }
        if (drafts.isEmpty()) {
            assets.markFailed(id, token, "NO_CONTENT");
            return;
        }
        if (!publisher.publish(a, token, drafts, descriptions)) return;
        log.info("doc_processed assetId={} blocks={} sections={} ms={}",
                id, document.blocks().size(), drafts.size(), (System.nanoTime() - started) / 1_000_000);
    }
}
