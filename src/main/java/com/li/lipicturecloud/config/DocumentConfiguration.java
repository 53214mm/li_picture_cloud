package com.li.lipicturecloud.config;

import com.li.lipicturecloud.application.document.DocumentFiles;
import com.li.lipicturecloud.infrastructure.document.PdfPageReader;
import com.li.lipicturecloud.manager.CosManager;
import org.springframework.context.annotation.*;

@Configuration
public class DocumentConfiguration {
    @Bean PdfPageReader pdfPageReader() { return new PdfPageReader(PdfPageReader.Limits.defaults()); }
    @Bean DocumentFiles documentFiles(CosManager cos) { return new DocumentFiles(cos); }
}
