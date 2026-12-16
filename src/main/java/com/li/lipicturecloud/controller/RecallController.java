package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.recall.RecallAssets;
import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.common.*;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.manager.auth.SpaceAuthorizationAccessService;
import com.li.lipicturecloud.manager.auth.model.SpaceUserPermissionConstant;
import com.li.lipicturecloud.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/recall")
@RequiredArgsConstructor
public class RecallController {
    private final RecallProperties properties;
    private final RecallAssets assets;
    private final UserService users;
    private final SpaceAuthorizationAccessService authorization;

    @PostMapping("/pictures/{pictureId}/retry")
    public BaseResponse<Boolean> retry(@PathVariable long pictureId,HttpServletRequest request) {
        requireEnabled();
        long userId=users.getLoginUser(request).getId();
        authorization.checkForUser(SpaceUserPermissionConstant.PICTURE_EDIT,pictureId,userId);
        ThrowUtils.throwIf(!assets.retry(pictureId),ErrorCode.OPERATION_ERROR,"只有整理失败的图片可以重试");
        return ResultUtils.success(true);
    }

    private final org.springframework.beans.factory.ObjectProvider<com.li.lipicturecloud.application.recall.RecallSearchService> searches;

    public record SearchRequest(String query) {}

    @PostMapping("/searches")
    public BaseResponse<com.li.lipicturecloud.application.recall.RecallSearchService.Created> create(
            @RequestBody SearchRequest input,HttpServletRequest request) {
        requireEnabled();
        return ResultUtils.success(searches.getObject().create(users.getLoginUser(request).getId(),input.query()));
    }

    @GetMapping("/searches/{id}")
    public BaseResponse<com.li.lipicturecloud.application.recall.RecallSearchService.Results> get(
            @PathVariable String id,@RequestParam(defaultValue="one") String view,
            @RequestParam(defaultValue="0") int cursor,HttpServletRequest request) {
        requireEnabled();
        return ResultUtils.success(searches.getObject().get(users.getLoginUser(request).getId(),id,view,cursor));
    }

    private final com.li.lipicturecloud.application.document.DocumentService documents;

    @PostMapping("/documents/{documentId}/retry")
    public BaseResponse<Boolean> retryDocument(@PathVariable long documentId, HttpServletRequest request) {
        requireEnabled();
        documents.retry(documentId, users.getLoginUser(request).getId());
        return ResultUtils.success(true);
    }

    private void requireEnabled() {
        ThrowUtils.throwIf(!properties.enabled(),ErrorCode.OPERATION_ERROR,"找图功能暂未开启");
    }
}
