package com.li.lipicturecloud.application.document;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.RecallAssets;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.infrastructure.document.TestPdfs;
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
    @CsvSource({"g.txt,只能上传 PDF 文件", "fake.pdf,文件不是有效的 PDF", "locked.pdf,暂不支持需要密码才能打开的 PDF",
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
}
