package com.li.lipicturecloud.application.document;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.RecallAssets;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.infrastructure.document.TestPdfs;
import com.li.lipicturecloud.infrastructure.document.TestDocx;
import com.li.lipicturecloud.infrastructure.document.DocumentFormat;
import com.li.lipicturecloud.infrastructure.document.TextBlock;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectInputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.util.HashMap;
import static java.nio.charset.StandardCharsets.UTF_8;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.manager.auth.SpaceAuthorizationAccessService;
import com.li.lipicturecloud.manager.auth.model.SpaceUserPermissionConstant;
import com.li.lipicturecloud.model.dto.document.DocumentQueryRequest;
import com.li.lipicturecloud.model.vo.DocumentVO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:documents;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@org.springframework.test.context.jdbc.Sql("classpath:picture-copy-schema.sql")
class DocumentServiceTest {
    @Autowired DocumentService service;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean CosManager cos;
    @MockitoBean SpaceAuthorizationAccessService auth;
    @MockitoBean RecallAssets recall;
    @TempDir Path dir;

    @BeforeEach void setUp() {
        jdbc.update("INSERT INTO space(id, userId, maxCount, maxSize, totalCount, totalSize) VALUES(5,99,100,104857600,0,0)");
    }

    @AfterEach void clean() {
        jdbc.update("DELETE FROM document WHERE spaceId=5");
        jdbc.update("DELETE FROM space WHERE id=5");
    }

    MockMultipartFile pdf(String name,int pages) throws IOException {
        return new MockMultipartFile("file",name,"application/pdf",
                Files.readAllBytes(TestPdfs.text(dir,name,pages,Map.of())));
    }

    @Test void uploadStoresPrivateObjectRecordsDocumentAndQueuesRecall() throws Exception {
        DocumentVO vo = service.upload(pdf("开题报告.pdf", 7), 5L, 99L);
        assertThat(vo.getPageCount()).isEqualTo(7);
        assertThat(vo.getName()).isEqualTo("开题报告.pdf");
        verify(auth).checkSpaceForUser(SpaceUserPermissionConstant.PICTURE_UPLOAD, 5L, 99L);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(cos).putPrivateObject(key.capture(), any(File.class), eq("application/pdf"));
        assertThat(key.getValue()).startsWith("document/5/").endsWith(".pdf").doesNotContain("开题报告");
        verify(recall).documentStored(eq(vo.getId()), eq(5L), eq(99L), eq("开题报告.pdf"), any());
        assertThat(jdbc.queryForMap("SELECT totalCount, totalSize FROM space WHERE id = 5"))
                .containsEntry("totalcount", 1L).containsEntry("totalsize", vo.getFileSize());
    }

    @Test void pdfUploadsAreRecordedAsPdfFormat() throws Exception {
        var vo = service.upload(pdf("a.pdf", 2), 5L, 99L);
        assertThat(vo.getFormat()).isEqualTo("PDF");
        assertThat(jdbc.queryForObject("SELECT format FROM document WHERE id = ?", String.class, vo.getId())).isEqualTo("PDF");
    }

    @ParameterizedTest
    @CsvSource({"g.pptx,暂不支持这种格式，可以上传 PDF、Word（.docx）、Markdown（.md）或 TXT 文件", "fake.pdf,文件不是有效的 PDF", "locked.pdf,暂不支持需要密码才能打开的 PDF",
                "many.pdf,PDF 最多 100 页"})
    void rejectsBadFilesBeforeTouchingCos(String name, String message) throws Exception {
        byte[] data = switch (name) {
            case "locked.pdf" -> Files.readAllBytes(TestPdfs.encrypted(dir, "secret"));
            case "many.pdf" -> Files.readAllBytes(TestPdfs.text(dir, name, 101, Map.of()));
            default -> "invalid".getBytes();
        };
        var upload = new MockMultipartFile("file",name,"application/pdf",data);
        assertThatThrownBy(() -> service.upload(upload,5L,99L)).isInstanceOf(BusinessException.class).hasMessage(message);
        verifyNoInteractions(cos,recall);
    }

    @Test void rejectsOversizedFileBeforeReadingIt() {
        var upload = new MockMultipartFile("file","big.pdf","application/pdf",new byte[20*1024*1024+1]);
        assertThatThrownBy(() -> service.upload(upload,5L,99L)).hasMessage("PDF 不能超过 20MB");
        verifyNoInteractions(cos,recall);
    }

    @Test void uploadWithoutPermissionNeverReachesCos() {
        doThrow(new BusinessException(ErrorCode.NO_AUTH_ERROR)).when(auth).checkSpaceForUser(any(), any(), any());
        assertThatThrownBy(() -> service.upload(pdf("a.pdf", 1), 5L, 98L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(cos, recall);
    }

    @Test void fullSpaceIsRejected() {
        jdbc.update("UPDATE space SET totalCount=maxCount WHERE id=5");
        assertThatThrownBy(() -> service.upload(pdf("a.pdf",1),5L,99L)).hasMessage("空间条数不足");
        verifyNoInteractions(cos,recall);
    }

    @Test void rollsBackQuotaAndRemovesObjectIfRecallRegistrationFails() {
        doThrow(new IllegalStateException("db unavailable")).when(recall)
                .documentStored(anyLong(),anyLong(),anyLong(),anyString(),any());
        assertThatThrownBy(() -> service.upload(pdf("a.pdf",1),5L,99L)).hasMessage("db unavailable");
        verify(cos).deleteObject(startsWith("document/5/"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM document",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT totalCount FROM space WHERE id=5",Long.class)).isZero();
    }

    @Test void deleteRemovesRowReturnsQuotaAndDeletesObjectAfterCommit() throws Exception {
        DocumentVO vo = service.upload(pdf("a.pdf", 1), 5L, 99L);
        service.delete(vo.getId(), 99L);
        verify(auth).checkSpaceForUser(SpaceUserPermissionConstant.PICTURE_DELETE, 5L, 99L);
        verify(recall).documentRemoved(vo.getId());
        verify(cos).deleteObject(startsWith("document/5/"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM document", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT totalCount FROM space WHERE id = 5", Long.class)).isZero();
    }

    @Test void openFileChecksViewPermissionBeforeReadingCos() throws Exception {
        DocumentVO vo = service.upload(pdf("a.pdf", 1), 5L, 99L);
        doThrow(new BusinessException(ErrorCode.NO_AUTH_ERROR)).when(auth)
                .checkSpaceForUser(SpaceUserPermissionConstant.PICTURE_VIEW, 5L, 98L);
        assertThatThrownBy(() -> service.openFile(vo.getId(), 98L)).isInstanceOf(BusinessException.class);
        verify(cos, never()).getObject(any());
    }

    @Test void listAndDetailReportPageCountsOnlyForReadyDocuments() throws Exception {
        var partial = service.upload(pdf("partial.pdf", 5), 5L, 99L);
        var complete = service.upload(pdf("complete.pdf", 3), 5L, 99L);
        var pending = service.upload(pdf("pending.pdf", 2), 5L, 99L);
        assertThat(pending.getReadyPages()).isNull();
        when(recall.statusByDocumentIds(anyCollection())).thenReturn(Map.of(
                partial.getId(), "READY", complete.getId(), "READY", pending.getId(), "PROCESSING"));
        when(recall.readyPagesByDocumentIds(anyCollection())).thenReturn(Map.of(
                partial.getId(), 4, complete.getId(), 3));
        DocumentQueryRequest query = new DocumentQueryRequest();
        query.setSpaceId(5L);

        assertThat(service.listPage(query, 99L).getRecords())
                .extracting(DocumentVO::getId, DocumentVO::getPageCount, DocumentVO::getReadyPages)
                .containsExactlyInAnyOrder(tuple(partial.getId(), 5, 4), tuple(complete.getId(), 3, 3),
                        tuple(pending.getId(), 2, null));
        verify(recall).readyPagesByDocumentIds(argThat(ids ->
                ids.size() == 2 && ids.containsAll(List.of(partial.getId(), complete.getId()))));
        assertThat(service.getVO(partial.getId(), 99L).getReadyPages()).isEqualTo(4);
        assertThat(service.getVO(pending.getId(), 99L).getReadyPages()).isNull();
    }

    @Test void voNeverExposesStorageKey() throws Exception {
        DocumentVO vo = service.upload(pdf("a.pdf", 1), 5L, 99L);
        assertThat(new ObjectMapper().writeValueAsString(vo)).doesNotContain("cosKey").doesNotContain("document/5/");
    }

    final Map<String, String> stored = new HashMap<>();

    void captureContents() {
        doAnswer(call -> {
            String key = call.getArgument(0);
            if (key.endsWith(".blocks.json")) stored.put(key, Files.readString(((File) call.getArgument(1)).toPath()));
            return null;
        }).when(cos).putPrivateObject(anyString(), any(File.class), anyString());
    }

    MockMultipartFile file(String name, byte[] data) { return new MockMultipartFile("file", name, "application/octet-stream", data); }

    @Test void wordUploadStoresOriginalAndBlocksAndQueuesTextRecall() throws Exception {
        captureContents();
        DocumentVO vo = service.upload(file("会议纪要.docx", TestDocx.bytes(TestDocx.h("Heading1", "现场记录") + TestDocx.p("完成青松七号校准"))), 5L, 99L);
        assertThat(vo.getFormat()).isEqualTo("DOCX");
        assertThat(vo.getPageCount()).isEqualTo(2);                       // TEXT 的 pageCount 是块数
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(cos).putPrivateObject(key.capture(), any(File.class), eq(DocumentFormat.DOCX.contentType()));
        assertThat(key.getValue()).startsWith("document/5/").endsWith(".docx").doesNotContain("会议纪要");
        verify(cos).putPrivateObject(eq(DocumentContents.keyOf(key.getValue())), any(File.class), eq("application/json"));
        assertThat(stored.get(DocumentContents.keyOf(key.getValue())))
                .contains("\"version\":1").contains("\"no\":1").contains("现场记录").contains("青松七号校准");
        verify(recall).textDocumentStored(eq(vo.getId()), eq(5L), eq(99L), eq("会议纪要.docx"), any());
        verify(recall, never()).documentStored(anyLong(), anyLong(), anyLong(), anyString(), any());
        assertThat(jdbc.queryForMap("SELECT totalCount, totalSize FROM space WHERE id = 5"))
                .containsEntry("totalcount", 1L).containsEntry("totalsize", vo.getFileSize());
    }

    @Test void markdownAndGbkTextAreAccepted() throws Exception {
        assertThat(service.upload(file("笔记.md", "# 标题\n\n正文".getBytes(UTF_8)), 5L, 99L).getFormat()).isEqualTo("MD");
        assertThat(service.upload(file("随记.txt", "竹简驿站迁址".getBytes(Charset.forName("GBK"))), 5L, 99L).getFormat()).isEqualTo("TXT");
        verify(recall, times(2)).textDocumentStored(anyLong(), eq(5L), eq(99L), anyString(), any());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "旧版.doc|暂不支持这种格式，可以上传 PDF、Word（.docx）、Markdown（.md）或 TXT 文件",
            "演示.ppt|暂不支持这种格式，可以上传 PDF、Word（.docx）、Markdown（.md）或 TXT 文件",
            "演示.pptx|暂不支持这种格式，可以上传 PDF、Word（.docx）、Markdown（.md）或 TXT 文件",
            "伪装.docx|文件不是有效的 Word（.docx）文档",
            "加密.docx|这份 Word 是旧版格式或设置了密码，请另存为不加密的 .docx 后再上传",
            "乱码.txt|无法识别文本编码（支持 UTF-8 和 GBK），请另存为 UTF-8 后再上传",
            "宽字符.txt|暂不支持 UTF-16 等编码的文本，请另存为 UTF-8 后再上传",
            "空白.md|文档里没有可找回的文字（暂不识别图片）",
            "只有标题.md|文档里没有可找回的文字（暂不识别图片）"})
    void rejectsUnsupportedOrUnreadableTextDocumentsWithoutSideEffects(String name, String message) {
        byte[] data = switch (name) {
            case "加密.docx" -> new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 0, 0};
            case "乱码.txt" -> new byte[]{(byte) 0x81, 0x20, (byte) 0xFF, (byte) 0xFE, (byte) 0x80};
            case "宽字符.txt" -> "\uFEFF文本".getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
            case "空白.md" -> " \n\n".getBytes(UTF_8);
            case "只有标题.md" -> "# 标题\n## 小节".getBytes(UTF_8);
            default -> "invalid".getBytes(UTF_8);
        };
        assertThatThrownBy(() -> service.upload(file(name, data), 5L, 99L)).isInstanceOf(BusinessException.class).hasMessage(message);
        verifyNoInteractions(cos, recall);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM document", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT totalCount FROM space WHERE id=5", Long.class)).isZero();
    }

    @Test void oversizedTextDocumentUsesGenericMessage() {
        assertThatThrownBy(() -> service.upload(file("big.txt", new byte[20 * 1024 * 1024 + 1]), 5L, 99L)).hasMessage("文件不能超过 20MB");
        verifyNoInteractions(cos, recall);
    }

    @Test void rollbackRemovesOriginalAndContentObjects() {
        doThrow(new IllegalStateException("db unavailable")).when(recall)
                .textDocumentStored(anyLong(), anyLong(), anyLong(), anyString(), any());
        assertThatThrownBy(() -> service.upload(file("a.txt", "正文".getBytes(UTF_8)), 5L, 99L)).hasMessage("db unavailable");
        verify(cos).deleteObject(argThat(k -> k.startsWith("document/5/") && k.endsWith(".txt")));
        verify(cos).deleteObject(argThat(k -> k.startsWith("document/5/") && k.endsWith(".txt.blocks.json")));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM document", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT totalCount FROM space WHERE id=5", Long.class)).isZero();
    }

    @Test void deletingTextDocumentRemovesBothObjectsAfterCommit() throws Exception {
        DocumentVO vo = service.upload(file("a.md", "正文".getBytes(UTF_8)), 5L, 99L);
        service.delete(vo.getId(), 99L);
        verify(cos).deleteObject(argThat(k -> k.endsWith(".md")));
        verify(cos).deleteObject(argThat(k -> k.endsWith(".md.blocks.json")));
        assertThat(jdbc.queryForObject("SELECT totalCount FROM space WHERE id = 5", Long.class)).isZero();
    }

    @Test void contentIsReturnedOnlyAfterViewPermissionAndNeverForPdf() throws Exception {
        captureContents();
        DocumentVO vo = service.upload(file("a.md", "# 标题\n\n正文".getBytes(UTF_8)), 5L, 99L);
        String contentKey = stored.keySet().iterator().next();
        var object = new COSObject();
        object.setObjectContent(new COSObjectInputStream(new ByteArrayInputStream(stored.get(contentKey).getBytes(UTF_8)), mock(org.apache.http.client.methods.HttpRequestBase.class)));
        when(cos.getObject(contentKey)).thenReturn(object);

        var content = service.openContent(vo.getId(), 99L);
        assertThat(content.format()).isEqualTo("MD");
        assertThat(content.name()).isEqualTo("a.md");
        assertThat(content.blocks()).extracting(TextBlock::no, TextBlock::type, TextBlock::text)
                .containsExactly(tuple(1, "h", "标题"), tuple(2, "p", "正文"));
        verify(auth).checkSpaceForUser(SpaceUserPermissionConstant.PICTURE_VIEW, 5L, 99L);

        doThrow(new BusinessException(ErrorCode.NO_AUTH_ERROR)).when(auth)
                .checkSpaceForUser(SpaceUserPermissionConstant.PICTURE_VIEW, 5L, 98L);
        assertThatThrownBy(() -> service.openContent(vo.getId(), 98L)).isInstanceOf(BusinessException.class);
        DocumentVO pdf = service.upload(pdf("a.pdf", 1), 5L, 99L);
        assertThatThrownBy(() -> service.openContent(pdf.getId(), 99L)).isInstanceOf(BusinessException.class);
        verify(cos, times(1)).getObject(any());                          // 无权和 PDF 都没碰 COS
    }

    static String markdownSections(int n) {
        var md = new StringBuilder();
        for (int i = 0; i < n; i++) md.append("# 节").append(i).append("\n正文\n\n");   // 每节 1 个检索段
        return md.toString();
    }
    static final String TWO_HUNDRED_THOUSAND = ("字".repeat(1000) + "\n").repeat(200);   // 正好 20 万字、200 段

    @Test void contentAtEachLimitIsAccepted() throws Exception {
        assertThat(service.upload(file("刚好20万字.txt", TWO_HUNDRED_THOUSAND.getBytes(UTF_8)), 5L, 99L).getFormat()).isEqualTo("TXT");
        assertThat(service.upload(file("刚好600段.md", markdownSections(600).getBytes(UTF_8)), 5L, 99L).getPageCount()).isEqualTo(1200);
        var many = new StringBuilder();
        for (int i = 1; i <= 1500; i++) many.append("第").append(i).append("段\n");          // 1500 个自然段，合并后远少于 600 段
        assertThat(service.upload(file("自然段多.txt", many.toString().getBytes(UTF_8)), 5L, 99L).getPageCount()).isEqualTo(1500);
        verify(recall, times(3)).textDocumentStored(anyLong(), eq(5L), eq(99L), anyString(), any());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"多一字.txt|文档文字超过 20 万字，暂不支持", "多一段.md|文档切分后超过 600 个检索段，请拆分后上传"})
    void contentOverOneLimitIsRejectedWithoutSideEffects(String name, String message) {
        byte[] data = name.endsWith(".txt") ? (TWO_HUNDRED_THOUSAND + "字").getBytes(UTF_8) : markdownSections(601).getBytes(UTF_8);
        assertThatThrownBy(() -> service.upload(file(name, data), 5L, 99L)).isInstanceOf(BusinessException.class).hasMessage(message);
        verifyNoInteractions(cos, recall);                                  // 无 COS 对象、未入队、无向量
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM document", Long.class)).isZero();
        assertThat(jdbc.queryForMap("SELECT totalCount, totalSize FROM space WHERE id = 5"))
                .containsEntry("totalcount", 0L).containsEntry("totalsize", 0L);
    }

    @Test void failedDocumentsCarryASafeReasonOthersDoNot() throws Exception {
        var text = service.upload(file("a.md", "正文".getBytes(UTF_8)), 5L, 99L);
        var noCode = service.upload(file("b.txt", "正文".getBytes(UTF_8)), 5L, 99L);
        var ready = service.upload(pdf("c.pdf", 1), 5L, 99L);
        when(recall.statusByDocumentIds(anyCollection())).thenReturn(Map.of(
                text.getId(), "FAILED", noCode.getId(), "FAILED", ready.getId(), "READY"));
        when(recall.failCodesByDocumentIds(anyCollection())).thenReturn(Map.of(text.getId(), "SOURCE_ERROR"));
        DocumentQueryRequest query = new DocumentQueryRequest();
        query.setSpaceId(5L);
        assertThat(service.listPage(query, 99L).getRecords()).extracting(DocumentVO::getId, DocumentVO::getFailReason)
                .containsExactlyInAnyOrder(tuple(text.getId(), "读取文档内容时出错，可以稍后重试"),
                        tuple(noCode.getId(), "整理时出错，可以稍后重试"), tuple(ready.getId(), null));
        verify(recall).failCodesByDocumentIds(argThat(ids -> ids.size() == 2 && !ids.contains(ready.getId())));   // 只查失败的，一次批量
    }

    @Test void failureMessagesNeverEchoTheCode() {
        assertThat(DocumentFailures.message("NO_CONTENT")).isEqualTo("文档里没有可用于找回的正文");
        assertThat(DocumentFailures.message("INDEX_ERROR")).isEqualTo("写入找回索引时出错，可以稍后重试");
        assertThat(DocumentFailures.message("java.io.IOException: /tmp/x document/5/k.docx")).isEqualTo("整理时出错，可以稍后重试");
    }

    @Test void textUploadChecksCapacityAndPermissionBeforeWritingAnything() {
        var data = file("a.txt", "正文".getBytes(UTF_8));
        jdbc.update("UPDATE space SET maxSize = 1 WHERE id=5");
        assertThatThrownBy(() -> service.upload(data, 5L, 99L)).hasMessage("空间大小不足");
        doThrow(new BusinessException(ErrorCode.NO_AUTH_ERROR)).when(auth)
                .checkSpaceForUser(SpaceUserPermissionConstant.PICTURE_UPLOAD, 5L, 98L);
        assertThatThrownBy(() -> service.upload(data, 5L, 98L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(cos, recall);
    }

    @Test void failedSidecarUploadRemovesBothKeysAndNeverQueues() {
        doThrow(new IllegalStateException("write failed")).when(cos)
                .putPrivateObject(endsWith(".blocks.json"), any(File.class), eq("application/json"));
        assertThatThrownBy(() -> service.upload(file("a.md", "正文".getBytes(UTF_8)), 5L, 99L))
                .isInstanceOf(RuntimeException.class);
        verify(cos).deleteObject(endsWith(".md"));
        verify(cos).deleteObject(endsWith(".md.blocks.json"));
        verifyNoInteractions(recall);
        assertThat(jdbc.queryForObject("SELECT totalSize FROM space WHERE id=5", Long.class)).isZero();
    }

    @Test void readyTextNeverUsesPdfCounts() {
        var vo = service.upload(file("a.txt", "正文".getBytes(UTF_8)), 5L, 99L);
        when(recall.statusByDocumentIds(anyCollection())).thenReturn(Map.of(vo.getId(), "READY"));
        assertThat(service.getVO(vo.getId(), 99L).getReadyPages()).isNull();
        verify(recall, never()).readyPagesByDocumentIds(anyCollection());
    }
    @Test void corruptSidecarCannotReturnMisnumberedContent() throws Exception {
        captureContents();
        var vo = service.upload(file("a.md", "正文".getBytes(UTF_8)), 5L, 99L);
        var entry = stored.entrySet().iterator().next();
        for (String invalid : List.of(entry.getValue().replace("\"no\":1", "\"no\":2"),
                entry.getValue().replace("\"MD\"", "\"TXT\""), "null")) {
            var object = new COSObject();
            object.setObjectContent(new COSObjectInputStream(new ByteArrayInputStream(invalid.getBytes(UTF_8)), mock(org.apache.http.client.methods.HttpRequestBase.class)));
            when(cos.getObject(entry.getKey())).thenReturn(object);
            assertThatThrownBy(() -> service.openContent(vo.getId(), 99L))
                    .isInstanceOf(BusinessException.class).hasMessage("暂时读不到文档内容，请稍后再试");
        }
    }
}
