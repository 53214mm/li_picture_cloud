package com.li.lipicturecloud.application.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.recall.Understanding;
import jakarta.servlet.ServletContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.device.enabled=true", "server.servlet.context-path=/",
        "spring.datasource.url=jdbc:h2:mem:device_disk;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"})
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class DeviceIngestNoDiskTest {
    @Autowired DeviceRepository devices;
    @Autowired ServletContext context;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @MockitoBean UnderstandingModel model;
    @MockitoBean RecallEmbedder embedder;
    @MockitoBean RecallQuota quota;
    @MockitoBean RecallIndex index;

    private Set<Path> files() throws IOException {
        Set<Path> files = new HashSet<>();
        var work = ((File)context.getAttribute(ServletContext.TEMPDIR)).toPath();
        try (var tmp = Files.walk(Path.of(System.getProperty("java.io.tmpdir")));
             var tomcat = Files.walk(work)) {
            tmp.filter(Files::isRegularFile).forEach(files::add);
            tomcat.filter(Files::isRegularFile).forEach(files::add);
        }
        return files;
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void uploadLeavesNoFilesAndNoImageInLogs(CapturedOutput output, @TempDir Path isolatedTmp) throws Exception {
        String token = UUID.randomUUID().toString();
        var device = devices.insert(9,"pc",DeviceTokens.sha256Hex(token));
        devices.createSource(device.id(),9,"folder",1);
        when(model.understandBrief(any())).thenReturn(new UnderstandingModel.Result(
                new Understanding("","app","blue","ok",List.of()),"flash","brief",20,5));
        when(embedder.embedAll(anyList())).thenReturn(List.of(new float[]{1},new float[]{2}));
        when(quota.forCurrentDay()).thenReturn(quota);
        when(quota.tryAcquire(RecallQuota.Kind.UNDERSTAND,9)).thenReturn(true);
        byte[] jpeg = new byte[1572864-512];
        new Random(7).nextBytes(jpeg);
        jpeg[0]=-1;
        jpeg[1]=-40;
        String ocr="private-ocr-marker";
        String name="private-upload-marker.jpg";
        var upload = new DeviceAssetUpload("f".repeat(64),name,java.time.Instant.now(),1600,900,ocr,jpeg);
        byte[] json = mapper.writeValueAsBytes(upload);
        assertThat(json.length).isBetween(2096128,2097152);
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization","Device "+token);
        // Other processes also create files in Windows TEMP. Isolate this JVM during the request.
        String original = System.setProperty("java.io.tmpdir", isolatedTmp.toString());
        ResponseEntity<String> reply;
        try {
            var before=files();
            reply=http.postForEntity("/device/assets",new HttpEntity<>(json,headers),String.class);
            var after=files();
            after.removeAll(before);
            assertThat(after.size()).isZero();
        } finally {
            System.setProperty("java.io.tmpdir", original);
        }
        assertThat(reply.getStatusCode().value()).isEqualTo(200);
        assertThat(mapper.readTree(reply.getBody()).at("/data/status").asText()).isEqualTo("READY");
        String prefix=Base64.getEncoder().encodeToString(Arrays.copyOf(jpeg,30));
        for (String marker : List.of(prefix,ocr,name,token))
            assertThat(output.getAll().contains(marker)).isFalse();
    }
}
