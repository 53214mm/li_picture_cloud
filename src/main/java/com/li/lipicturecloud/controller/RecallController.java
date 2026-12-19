package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.recall.RecallAssets;
import com.li.lipicturecloud.application.device.DesktopCaller;
import com.li.lipicturecloud.application.device.DesktopContext;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.Optional;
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
@lombok.extern.slf4j.Slf4j
@RequestMapping("/recall")
@RequiredArgsConstructor
public class RecallController {
    private final RecallProperties properties;
    private final RecallAssets assets;
    private final UserService users;
    private final SpaceAuthorizationAccessService authorization;
    private DesktopCaller desktopCaller;

    @Autowired(required = false)
    public void setDesktopCaller(DesktopCaller caller) {
        this.desktopCaller = caller;
    }

    private Optional<DesktopContext> desktop(HttpServletRequest request, long userId) {
        if (desktopCaller == null) return Optional.empty();
        String token = request.getHeader("X-LPC-Device");
        if (token == null) return Optional.empty();
        try {
            return desktopCaller.resolve(token, userId);
        } catch (RuntimeException e) {
            log.warn("keep_device_lookup_failed error={}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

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
        long userId = users.getLoginUser(request).getId();
        var service = searches.getObject();
        var who = desktop(request, userId);
        return ResultUtils.success(who.isPresent() ? service.createForDesktop(who.get(), input.query())
                : service.create(userId, input.query()));
    }

    @GetMapping("/searches/{id}")
    public BaseResponse<com.li.lipicturecloud.application.recall.RecallSearchService.Results> get(
            @PathVariable String id,@RequestParam(defaultValue="one") String view,
            @RequestParam(defaultValue="0") int cursor,HttpServletRequest request) {
        requireEnabled();
        long userId = users.getLoginUser(request).getId();
        var service = searches.getObject();
        var who = desktop(request, userId);
        return ResultUtils.success(who.isPresent() ? service.getForDesktop(who.get(), id, view, cursor)
                : service.get(userId, id, view, cursor));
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
