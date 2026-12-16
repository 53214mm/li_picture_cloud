package com.li.lipicturecloud.application.document;

import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.model.entity.Document;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DocumentFilesTest {
    @TempDir Path directory;

    @Test void removesDownloadedCopyWhenClosingObjectStreamFails() throws Exception {
        var cos = mock(CosManager.class);
        var object = new COSObject();
        object.setObjectContent(new COSObjectInputStream(new ByteArrayInputStream(new byte[]{1,2,3}),null) {
            @Override public void close() throws IOException { throw new IOException("stream close failed"); }
        });
        var document = new Document();
        document.setCosKey("fixture");
        when(cos.getObject("fixture")).thenReturn(object);
        assertThatThrownBy(() -> new DocumentFiles(cos, directory).download(document))
                .isInstanceOf(UncheckedIOException.class).hasRootCauseMessage("stream close failed");
        try (var copies = Files.list(directory)) { assertThat(copies).isEmpty(); }
    }
}
