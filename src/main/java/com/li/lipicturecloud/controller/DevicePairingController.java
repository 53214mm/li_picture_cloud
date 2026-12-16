package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.device.DevicePairingService;
import com.li.lipicturecloud.common.BaseResponse;
import com.li.lipicturecloud.common.ResultUtils;
import com.li.lipicturecloud.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
@RequestMapping(value = "/device/pairings", produces = "application/json")
@RequiredArgsConstructor
public class DevicePairingController {
    private final DevicePairingService service;
    private final UserService users;

    public record CreateRequest(String deviceName) {}
    public record TokenRequest(String pollSecret) {
        @Override public String toString() { return "TokenRequest[redacted]"; }
    }

    @PostMapping
    public BaseResponse<DevicePairingService.Created> create(@RequestBody CreateRequest body,
                                                              HttpServletRequest request) {
        String ip = request.getHeader("X-Real-IP");
        if (ip == null || ip.isBlank()) ip = request.getRemoteAddr();
        return ResultUtils.success(service.create(body.deviceName(), ip));
    }

    @PostMapping("/{pairingId}/token")
    public ResponseEntity<?> poll(@PathVariable String pairingId, @RequestBody TokenRequest body) {
        var issued = service.poll(pairingId, body.pollSecret());
        if (issued.isEmpty()) return ResponseEntity.accepted().body(ResultUtils.success(Map.of("status", "PENDING")));
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(ResultUtils.success(issued.get()));
    }

    @PostMapping("/{userCode}/approve")
    public BaseResponse<DevicePairingService.Approved> approve(@PathVariable String userCode,
                                                              HttpServletRequest request) {
        return ResultUtils.success(service.approve(userCode, users.getLoginUser(request).getId()));
    }
}
