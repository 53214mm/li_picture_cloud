package com.li.lipicturecloud.application.document;

import com.li.lipicturecloud.application.recall.RecallImageSource;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.model.entity.Document;
import com.qcloud.cos.exception.CosServiceException;
import java.io.*;
import java.nio.file.*;

public class DocumentFiles {
    private final CosManager cos;
    private final Path directory;

    public DocumentFiles(CosManager cos) {
        this(cos, Path.of(System.getProperty("java.io.tmpdir")));
    }

    DocumentFiles(CosManager cos, Path directory) {
        this.cos = cos;
        this.directory = directory;
    }

    public Path download(Document document) {
        try {
            Path path = Files.createTempFile(directory, "recall-pdf-", ".pdf");
            try (var content = cos.getObject(document.getCosKey()).getObjectContent()) {
                Files.copy(content, path, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | RuntimeException failure) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
                throw failure;
            }
            return path;
        } catch (CosServiceException failure) {
            if (failure.getStatusCode() == 404) throw new RecallImageSource.GoneException();
            throw failure;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
