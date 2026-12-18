package com.li.lipicturecloud.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.document.DocumentContents;
import com.li.lipicturecloud.infrastructure.document.TextDocumentReader;
import com.li.lipicturecloud.application.document.DocumentFiles;
import com.li.lipicturecloud.infrastructure.document.PdfPageReader;
import com.li.lipicturecloud.manager.CosManager;
import org.springframework.context.annotation.*;

@Configuration
public class DocumentConfiguration {
    @Bean PdfPageReader pdfPageReader() { return new PdfPageReader(PdfPageReader.Limits.defaults()); }
    @Bean DocumentFiles documentFiles(CosManager cos) { return new DocumentFiles(cos); }

    @Bean TextDocumentReader textDocumentReader() {
        return new TextDocumentReader(TextDocumentReader.Limits.defaults());
    }
    @Bean DocumentContents documentContents(ObjectMapper json) {
        return new DocumentContents(json);
    }
}
