package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.infrastructure.document.DocumentFormat;
import com.li.lipicturecloud.model.vo.TextDocumentContentVO;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.li.lipicturecloud.application.document.DocumentService;
import com.li.lipicturecloud.common.*;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.model.dto.document.DocumentQueryRequest;
import com.li.lipicturecloud.model.vo.DocumentVO;
import com.li.lipicturecloud.service.UserService;
import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/document")
@RequiredArgsConstructor
public class DocumentController {
    private final DocumentService documents;
    private final UserService users;

    @PostMapping("/upload")
    public BaseResponse<DocumentVO> upload(@RequestPart MultipartFile file, @RequestParam Long spaceId, HttpServletRequest request) {
        return ResultUtils.success(documents.upload(file, spaceId, users.getLoginUser(request).getId()));
    }

    @PostMapping("/list/page")
    public BaseResponse<Page<DocumentVO>> list(@RequestBody DocumentQueryRequest query, HttpServletRequest request) {
        return ResultUtils.success(documents.listPage(query, users.getLoginUser(request).getId()));
    }

    @GetMapping("/get/vo")
    public BaseResponse<DocumentVO> get(@RequestParam long id, HttpServletRequest request) {
        return ResultUtils.success(documents.getVO(id, users.getLoginUser(request).getId()));
    }

    @PostMapping("/delete")
    public BaseResponse<Boolean> delete(@RequestBody DeleteRequest input, HttpServletRequest request) {
        ThrowUtils.throwIf(input == null || input.getId() == null, ErrorCode.PARAMS_ERROR);
        documents.delete(input.getId(), users.getLoginUser(request).getId());
        return ResultUtils.success(true);
    }

    @GetMapping("/{id}/content")
    public BaseResponse<TextDocumentContentVO> content(@PathVariable long id, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return ResultUtils.success(documents.openContent(id, users.getLoginUser(request).getId()));
    }

    @GetMapping("/{id}/file")
    public void file(@PathVariable long id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        var opened = documents.openFile(id, users.getLoginUser(request).getId());
        try (var in = opened.content()) {
            response.setContentType(opened.format().contentType());
            response.setContentLengthLong(opened.size());
            response.setHeader("Content-Disposition", contentDisposition(opened.format(), opened.name()));
            response.setHeader("Cache-Control","private, no-store");
            response.setHeader("X-Content-Type-Options","nosniff");
            in.transferTo(response.getOutputStream());
        }
    }

    /** PDF 内联给 pdf.js；Word、Markdown、TXT 一律附件下载（需求038 D-11）。 */
    static String contentDisposition(DocumentFormat format, String name) {
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return (format == DocumentFormat.PDF ? "inline" : "attachment") + "; filename*=UTF-8''" + encoded;
    }
}
