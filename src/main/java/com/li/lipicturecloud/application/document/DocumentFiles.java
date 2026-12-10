package com.li.lipicturecloud.application.document;

import com.li.lipicturecloud.application.recall.RecallImageSource;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.model.entity.Document;
import com.qcloud.cos.exception.CosServiceException;
import lombok.RequiredArgsConstructor;
import java.io.*;
import java.nio.file.*;

@RequiredArgsConstructor
public class DocumentFiles {
    private final CosManager cos;

    public Path download(Document document) {
        try (var content = cos.getObject(document.getCosKey()).getObjectContent()) {
            Path path = Files.createTempFile("recall-pdf-", ".pdf");
            try {
                Files.copy(content, path, StandardCopyOption.REPLACE_EXISTING);
                return path;
            } catch (IOException | RuntimeException failure) {
                Files.deleteIfExists(path);
                throw failure;
            }
        } catch (CosServiceException failure) {
            if (failure.getStatusCode() == 404) throw new RecallImageSource.GoneException();
            throw failure;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
