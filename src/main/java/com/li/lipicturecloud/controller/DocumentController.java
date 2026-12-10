package com.li.lipicturecloud.controller;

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

    @GetMapping("/{id}/file")
    public void file(@PathVariable long id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        var opened = documents.openFile(id, users.getLoginUser(request).getId());
        try (var in = opened.content()) {
            response.setContentType("application/pdf");
            response.setContentLengthLong(opened.size());
            String name = URLEncoder.encode(opened.name(), StandardCharsets.UTF_8).replace("+", "%20");
            response.setHeader("Content-Disposition","inline; filename*=UTF-8''" + name);
            response.setHeader("Cache-Control","private, no-store");
            response.setHeader("X-Content-Type-Options","nosniff");
            in.transferTo(response.getOutputStream());
        }
    }
}
