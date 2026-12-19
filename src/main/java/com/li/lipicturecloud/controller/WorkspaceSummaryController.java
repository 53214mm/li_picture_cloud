package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.workspace.WorkspaceSummary;
import com.li.lipicturecloud.application.workspace.WorkspaceSummaryService;
import com.li.lipicturecloud.common.BaseResponse;
import com.li.lipicturecloud.common.ResultUtils;
import com.li.lipicturecloud.manager.auth.model.AuthorizationSubject;
import com.li.lipicturecloud.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WorkspaceSummaryController {
    private final UserService users;
    private final WorkspaceSummaryService summaries;

    public WorkspaceSummaryController(UserService users, WorkspaceSummaryService summaries) {
        this.users = users;
        this.summaries = summaries;
    }

    @GetMapping("/workspace/summary")
    public BaseResponse<WorkspaceSummary> summary(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        var user = users.getLoginUserEntity(request);
        return ResultUtils.success(summaries.summarize(new AuthorizationSubject(user.getId(), users.isAdmin(user))));
    }
}
