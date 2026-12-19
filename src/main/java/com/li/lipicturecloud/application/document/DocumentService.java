package com.li.lipicturecloud.application.document;

import com.li.lipicturecloud.infrastructure.document.DocumentFormat;
import com.li.lipicturecloud.infrastructure.document.TextDocument;
import com.li.lipicturecloud.infrastructure.document.TextDocumentReader;
import com.li.lipicturecloud.application.recall.TextChunks;
import com.li.lipicturecloud.model.vo.TextDocumentContentVO;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.li.lipicturecloud.application.recall.AfterCommit;
import com.li.lipicturecloud.application.recall.RecallAssets;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.infrastructure.document.PdfPageReader;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.manager.auth.SpaceAuthorizationAccessService;
import com.li.lipicturecloud.mapper.DocumentMapper;
import com.li.lipicturecloud.mapper.SpaceMapper;
import com.li.lipicturecloud.model.dto.document.DocumentQueryRequest;
import com.li.lipicturecloud.model.entity.Document;
import com.li.lipicturecloud.model.entity.Space;
import com.li.lipicturecloud.model.vo.DocumentVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static com.li.lipicturecloud.manager.auth.model.SpaceUserPermissionConstant.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentService {
    private static final long MAX_BYTES = 20L * 1024 * 1024;
    static final String UNSUPPORTED = "暂不支持这种格式，可以上传 PDF、Word（.docx）、Markdown（.md）或 TXT 文件";
    private final DocumentMapper documents;
    private final SpaceMapper spaces;
    private final SpaceAuthorizationAccessService auth;
    private final RecallAssets recall;
    private final PdfPageReader reader;
    private final CosManager cos;
    private final TransactionTemplate transactions;
    private final TextDocumentReader textReader;
    private final DocumentContents contents;

    public DocumentVO upload(MultipartFile file, Long spaceId, long userId) {
        ThrowUtils.throwIf(file == null || file.isEmpty(), ErrorCode.PARAMS_ERROR, "请选择文件");
        ThrowUtils.throwIf(spaceId == null || spaceId <= 0, ErrorCode.PARAMS_ERROR, "请选择空间");
        String name = Objects.toString(file.getOriginalFilename(), "").replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("\\p{Cntrl}", "").strip();
        DocumentFormat format = DocumentFormat.ofFileName(name);
        ThrowUtils.throwIf(format == null, ErrorCode.PARAMS_ERROR, UNSUPPORTED);
        int extension = format.extension().length();
        String base = name.substring(0, name.length() - extension);
        String fileName = base.substring(0, base.offsetByCodePoints(0, Math.min(200 - extension, base.codePointCount(0, base.length()))))
                + name.substring(name.length() - extension);
        long size = file.getSize();
        ThrowUtils.throwIf(size > MAX_BYTES, ErrorCode.PARAMS_ERROR, format == DocumentFormat.PDF ? "PDF 不能超过 20MB" : "文件不能超过 20MB");
        auth.checkSpaceForUser(PICTURE_UPLOAD, spaceId, userId);
        checkQuota(spaces.selectById(spaceId), size);
        return format == DocumentFormat.PDF ? uploadPdf(file, spaceId, userId, fileName, size)
                : uploadText(file, spaceId, userId, fileName, size, format);
    }

    private DocumentVO uploadPdf(MultipartFile file, long spaceId, long userId, String fileName, long size) {
        Path temp = null;
        try {
            temp = Files.createTempFile("doc-upload-", ".pdf");
            file.transferTo(temp);
            int pages = reader.inspect(temp).pageCount();
            String key = "document/" + spaceId + "/" + UUID.randomUUID() + ".pdf";
            return insert(spaceId, userId, fileName, size, pages, key, temp, DocumentFormat.PDF, null);
        } catch (PdfPageReader.InvalidPdfException failure) {
            String message = switch (failure.code()) {
                case "TOO_LARGE" -> "PDF 不能超过 20MB";
                case "TOO_MANY_PAGES" -> "PDF 最多 100 页";
                case "ENCRYPTED" -> "暂不支持需要密码才能打开的 PDF";
                default -> "文件不是有效的 PDF";
            };
            throw new BusinessException(ErrorCode.PARAMS_ERROR, message);
        } catch (IOException failure) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "文档上传失败");
        } finally {
            deleteTemp(temp);
        }
    }

    private DocumentVO uploadText(MultipartFile file, long spaceId, long userId, String fileName, long size, DocumentFormat format) {
        Path temp = null, blocks = null;
        try {
            temp = Files.createTempFile("doc-upload-", format.extension());
            file.transferTo(temp);
            TextDocument parsed = textReader.read(temp, format);
            int sections = TextChunks.drafts(parsed.blocks()).size();
            if (sections == 0) throw new TextDocumentReader.InvalidTextDocumentException("NO_TEXT");
            if (sections > TextChunks.MAX_SECTIONS) throw new TextDocumentReader.InvalidTextDocumentException("TOO_MANY_SECTIONS");
            blocks = Files.createTempFile("doc-blocks-", ".json");
            contents.write(parsed, blocks);
            String key = "document/" + spaceId + "/" + UUID.randomUUID() + format.extension();
            return insert(spaceId, userId, fileName, size, parsed.blocks().size(), key, temp, format, blocks);
        } catch (TextDocumentReader.InvalidTextDocumentException failure) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, textMessage(failure.code()));
        } catch (IOException | UncheckedIOException failure) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "文档上传失败");
        } finally {
            deleteTemp(temp);
            deleteTemp(blocks);
        }
    }

    static String textMessage(String code) {
        return switch (code) {
            case "TOO_LARGE" -> "文档内容过大，暂不支持";
            case "TOO_MANY_CHARS" -> "文档文字超过 20 万字，暂不支持";
            case "TOO_MANY_SECTIONS" -> "文档切分后超过 600 个检索段，请拆分后上传";
            case "LEGACY_OR_ENCRYPTED" -> "这份 Word 是旧版格式或设置了密码，请另存为不加密的 .docx 后再上传";
            case "UNSUPPORTED_ENCODING" -> "暂不支持 UTF-16 等编码的文本，请另存为 UTF-8 后再上传";
            case "UNKNOWN_ENCODING" -> "无法识别文本编码（支持 UTF-8 和 GBK），请另存为 UTF-8 后再上传";
            case "NO_TEXT" -> "文档里没有可找回的文字（暂不识别图片）";
            default -> "文件不是有效的 Word（.docx）文档";
        };
    }

    private void deleteTemp(Path path) {
        if (path == null) return;
        try { Files.deleteIfExists(path); }
        catch (IOException cleanup) { log.warn("document_temp_cleanup_failed error={}", cleanup.getClass().getSimpleName()); }
    }

    private void checkQuota(Space space, long size) {
        ThrowUtils.throwIf(space == null, ErrorCode.NOT_FOUND_ERROR, "空间不存在");
        ThrowUtils.throwIf(space.getTotalCount() >= space.getMaxCount(), ErrorCode.OPERATION_ERROR, "空间条数不足");
        ThrowUtils.throwIf(space.getMaxSize() - space.getTotalSize() < size, ErrorCode.OPERATION_ERROR, "空间大小不足");
    }

    private DocumentVO insert(long spaceId, long userId, String name, long size, int pages, String key, Path temp,
                              DocumentFormat format, Path blocks) {
        return transactions.execute(status -> {
            // 仅在回滚时删除对象，提交后的回调失败不能删除有效文档。
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCompletion(int outcome) {
                            if (outcome != STATUS_ROLLED_BACK) return;
                            deleteQuietly(key);
                            if (blocks != null) deleteQuietly(DocumentContents.keyOf(key));
                        }
                    });
            cos.putPrivateObject(key, temp.toFile(), format.contentType());
            if (blocks != null) cos.putPrivateObject(DocumentContents.keyOf(key), blocks.toFile(), "application/json");
            Space space = spaces.selectOne(new QueryWrapper<Space>().eq("id", spaceId).last("FOR UPDATE"));
            checkQuota(space, size);
            var document = new Document();
            document.setSpaceId(spaceId);
            document.setUserId(userId);
            document.setName(name);
            document.setPageCount(pages);
            document.setFileSize(size);
            document.setCosKey(key);
            document.setFormat(format.name());
            document.setCreateTime(new Date());
            documents.insert(document);
            adjustQuota(spaceId, 1, size);
            if (format == DocumentFormat.PDF) recall.documentStored(document.getId(), spaceId, userId, name, document.getCreateTime().toInstant());
            else recall.textDocumentStored(document.getId(), spaceId, userId, name, document.getCreateTime().toInstant());
            return vo(document);
        });
    }

    private void adjustQuota(long spaceId, int count, long bytes) {
        var update = new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Space>()
                .eq("id", spaceId).setSql("totalCount = totalCount + {0}, totalSize = totalSize + {1}",count,bytes);
        ThrowUtils.throwIf(spaces.update(null, update) != 1, ErrorCode.OPERATION_ERROR, "额度更新失败");
    }

    private static boolean isText(Document doc) { return doc.getFormat() != null && !"PDF".equals(doc.getFormat()); }

    public void delete(long id, long userId) {
        Document doc = authorized(id, userId, PICTURE_DELETE);
        transactions.executeWithoutResult(status -> {
            ThrowUtils.throwIf(documents.deleteById(id) != 1, ErrorCode.NOT_FOUND_ERROR, "文档不存在");
            recall.documentRemoved(id);
            adjustQuota(doc.getSpaceId(), -1, -doc.getFileSize());
            AfterCommit.run(() -> {
                deleteQuietly(doc.getCosKey());
                if (isText(doc)) deleteQuietly(DocumentContents.keyOf(doc.getCosKey()));
            });
        });
    }

    private void deleteQuietly(String key) {
        try { cos.deleteObject(key); }
        catch (RuntimeException failure) { log.warn("document_cos_cleanup_failed error={}", failure.getClass().getSimpleName()); }
    }

    public Page<DocumentVO> listPage(DocumentQueryRequest query, long userId) {
        ThrowUtils.throwIf(query == null || query.getSpaceId() == null || query.getPageSize() < 1
                || query.getPageSize() > 20 || query.getCurrent() < 1, ErrorCode.PARAMS_ERROR);
        auth.checkSpaceForUser(PICTURE_VIEW, query.getSpaceId(), userId);
        Page<Document> page = documents.selectPage(new Page<>(query.getCurrent(), query.getPageSize()),
                new QueryWrapper<Document>().eq("spaceId",query.getSpaceId()).orderByDesc("createTime","id"));
        var result = new Page<DocumentVO>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(toViews(page.getRecords()));
        return result;
    }

    private Document authorized(long id, long userId, String permission) {
        Document doc = documents.selectById(id);
        ThrowUtils.throwIf(doc == null, ErrorCode.NOT_FOUND_ERROR, "文档不存在");
        auth.checkSpaceForUser(permission, doc.getSpaceId(), userId);
        return doc;
    }

    public void retry(long id, long userId) {
        authorized(id, userId, PICTURE_EDIT);
        ThrowUtils.throwIf(!recall.retryDocument(id), ErrorCode.OPERATION_ERROR, "只有整理失败的文档可以重试");
    }

    private List<DocumentVO> toViews(List<Document> docs) {
        var ids = docs.stream().map(Document::getId).toList();
        var statuses = recall.statusByDocumentIds(ids);
        var readyIds = docs.stream().filter(d -> !isText(d) && "READY".equals(statuses.get(d.getId())))
                .map(Document::getId).toList();
        var failedIds = ids.stream().filter(id -> "FAILED".equals(statuses.get(id))).toList();
        Map<Long, Integer> counts = readyIds.isEmpty() ? Map.of() : recall.readyPagesByDocumentIds(readyIds);
        Map<Long, String> codes = failedIds.isEmpty() ? Map.of() : recall.failCodesByDocumentIds(failedIds);
        return docs.stream().map(d -> DocumentVO.of(d, statuses.get(d.getId()), counts.get(d.getId()),
                failedIds.contains(d.getId()) ? DocumentFailures.message(codes.get(d.getId())) : null)).toList();
    }

    private DocumentVO vo(Document doc) {
        return toViews(List.of(doc)).getFirst();
    }

    public DocumentVO getVO(long id, long userId) { return vo(authorized(id, userId, PICTURE_VIEW)); }

    public record OpenedFile(String name, long size, InputStream content, DocumentFormat format) {}
    public OpenedFile openFile(long id, long userId) {
        Document doc = authorized(id, userId, PICTURE_VIEW);
        DocumentFormat format = isText(doc) ? DocumentFormat.valueOf(doc.getFormat()) : DocumentFormat.PDF;
        return new OpenedFile(doc.getName(), doc.getFileSize(), cos.getObject(doc.getCosKey()).getObjectContent(), format);
    }

    public TextDocumentContentVO openContent(long id, long userId) {
        Document doc = authorized(id, userId, PICTURE_VIEW);
        ThrowUtils.throwIf(!isText(doc), ErrorCode.PARAMS_ERROR, "PDF 请在页面阅读器中打开");
        try (var in = cos.getObject(DocumentContents.keyOf(doc.getCosKey())).getObjectContent()) {
            var text = contents.read(in, doc);
            return new TextDocumentContentVO(doc.getId(), doc.getName(), doc.getFormat(), text.blocks());
        } catch (com.qcloud.cos.exception.CosServiceException failure) {
            if (failure.getStatusCode() == 404) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "文档不存在");
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "暂时读不到文档内容，请稍后再试");
        } catch (IOException failure) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "暂时读不到文档内容，请稍后再试");
        }
    }
}
