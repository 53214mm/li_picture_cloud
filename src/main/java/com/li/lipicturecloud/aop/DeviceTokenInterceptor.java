package com.li.lipicturecloud.aop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.device.DeviceContext;
import com.li.lipicturecloud.application.device.DeviceTokens;
import com.li.lipicturecloud.common.ResultUtils;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.device.DeviceStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.time.Clock;

@Component
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
@RequiredArgsConstructor
public class DeviceTokenInterceptor implements HandlerInterceptor {
    private final DeviceRepository devices;
    private final Clock clock;
    private final ObjectMapper json;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith("Device ") || header.substring(7).isBlank())
            return reject(response, "DEVICE_UNAUTHORIZED");
        var device = devices.findByTokenHash(DeviceTokens.sha256Hex(header.substring(7).trim())).orElse(null);
        if (device == null) return reject(response, "DEVICE_UNAUTHORIZED");
        if (device.status() != DeviceStatus.ACTIVE) return reject(response, "DEVICE_REVOKED");
        devices.touch(device.id(), clock.instant());
        request.setAttribute(DeviceContext.ATTR, new DeviceContext(device.id(), device.userId(), device.name()));
        return true;
    }

    private boolean reject(HttpServletResponse response, String code) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        json.writeValue(response.getWriter(), ResultUtils.error(40100, code));
        return false;
    }
}
