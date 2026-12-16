package com.li.lipicturecloud.application.document;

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
    private final DocumentMapper documents;
    private final SpaceMapper spaces;
    private final SpaceAuthorizationAccessService auth;
    private final RecallAssets recall;
    private final PdfPageReader reader;
    private final CosManager cos;
    private final TransactionTemplate transactions;

    public DocumentVO upload(MultipartFile file, Long spaceId, long userId) {
        ThrowUtils.throwIf(file == null || file.isEmpty(), ErrorCode.PARAMS_ERROR, "请选择文件");
        ThrowUtils.throwIf(spaceId == null || spaceId <= 0, ErrorCode.PARAMS_ERROR, "请选择空间");
        String name = Objects.toString(file.getOriginalFilename(), "").replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("\\p{Cntrl}", "").strip();
        ThrowUtils.throwIf(!name.toLowerCase(Locale.ROOT).endsWith(".pdf"), ErrorCode.PARAMS_ERROR, "只能上传 PDF 文件");
        String base = name.substring(0, name.length() - 4);
        String fileName = base.substring(0, base.offsetByCodePoints(0, Math.min(196, base.codePointCount(0, base.length())))) + name.substring(name.length() - 4);
        long size = file.getSize();
        ThrowUtils.throwIf(size > MAX_BYTES, ErrorCode.PARAMS_ERROR, "PDF 不能超过 20MB");
        auth.checkSpaceForUser(PICTURE_UPLOAD, spaceId, userId);
        checkQuota(spaces.selectById(spaceId), size);
        try {
            Path temp = Files.createTempFile("doc-upload-", ".pdf");
            try {
                file.transferTo(temp);
                int pages = reader.inspect(temp).pageCount();
                String key = "document/" + spaceId + "/" + UUID.randomUUID() + ".pdf";
                return insert(spaceId, userId, fileName, size, pages, key, temp);
            } finally {
                try { Files.deleteIfExists(temp); }
                catch (IOException cleanup) { log.warn("document_temp_cleanup_failed error={}", cleanup.getClass().getSimpleName()); }
            }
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
        }
    }

    private void checkQuota(Space space, long size) {
        ThrowUtils.throwIf(space == null, ErrorCode.NOT_FOUND_ERROR, "空间不存在");
        ThrowUtils.throwIf(space.getTotalCount() >= space.getMaxCount(), ErrorCode.OPERATION_ERROR, "空间条数不足");
        ThrowUtils.throwIf(space.getMaxSize() - space.getTotalSize() < size, ErrorCode.OPERATION_ERROR, "空间大小不足");
    }

    private DocumentVO insert(long spaceId, long userId, String name, long size, int pages, String key, Path temp) {
        return transactions.execute(status -> {
            // 仅在回滚时删除对象，提交后的回调失败不能删除有效文档。
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCompletion(int outcome) {
                            if (outcome == STATUS_ROLLED_BACK) deleteQuietly(key);
                        }
                    });
            cos.putPrivateObject(key, temp.toFile(), "application/pdf");
            Space space = spaces.selectOne(new QueryWrapper<Space>().eq("id", spaceId).last("FOR UPDATE"));
            checkQuota(space, size);
            var document = new Document();
            document.setSpaceId(spaceId);
            document.setUserId(userId);
            document.setName(name);
            document.setPageCount(pages);
            document.setFileSize(size);
            document.setCosKey(key);
            document.setCreateTime(new Date());
            documents.insert(document);
            adjustQuota(spaceId, 1, size);
            recall.documentStored(document.getId(), spaceId, userId, name, document.getCreateTime().toInstant());
            return vo(document);
        });
    }

    private void adjustQuota(long spaceId, int count, long bytes) {
        var update = new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Space>()
                .eq("id", spaceId).setSql("totalCount = totalCount + {0}, totalSize = totalSize + {1}",count,bytes);
        ThrowUtils.throwIf(spaces.update(null, update) != 1, ErrorCode.OPERATION_ERROR, "额度更新失败");
    }

    public void delete(long id, long userId) {
        Document doc = authorized(id, userId, PICTURE_DELETE);
        transactions.executeWithoutResult(status -> {
            ThrowUtils.throwIf(documents.deleteById(id) != 1, ErrorCode.NOT_FOUND_ERROR, "文档不存在");
            recall.documentRemoved(id);
            adjustQuota(doc.getSpaceId(), -1, -doc.getFileSize());
            AfterCommit.run(() -> deleteQuietly(doc.getCosKey()));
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
        var readyIds = ids.stream().filter(id -> "READY".equals(statuses.get(id))).toList();
        Map<Long, Integer> counts = readyIds.isEmpty() ? Map.of() : recall.readyPagesByDocumentIds(readyIds);
        return docs.stream().map(d -> DocumentVO.of(d, statuses.get(d.getId()), counts.get(d.getId()))).toList();
    }

    private DocumentVO vo(Document doc) {
        return toViews(List.of(doc)).getFirst();
    }

    public DocumentVO getVO(long id, long userId) { return vo(authorized(id, userId, PICTURE_VIEW)); }

    public record OpenedFile(String name, long size, InputStream content) {}
    public OpenedFile openFile(long id, long userId) {
        Document doc = authorized(id, userId, PICTURE_VIEW);
        return new OpenedFile(doc.getName(), doc.getFileSize(), cos.getObject(doc.getCosKey()).getObjectContent());
    }
}
