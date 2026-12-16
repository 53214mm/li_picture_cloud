package com.li.lipicturecloud.application.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.common.ResultUtils;
import com.li.lipicturecloud.config.DeviceProperties;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Semaphore;

public final class DeviceIngestGate implements Filter {
    private final long maxBytes;
    private final Semaphore permits;
    private final ObjectMapper json;

    public DeviceIngestGate(DeviceProperties properties, ObjectMapper json) {
        this.maxBytes = properties.maxBodyBytes();
        this.permits = new Semaphore(properties.ingestConcurrency());
        this.json = json;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!(request instanceof HttpServletRequest req) || !(response instanceof HttpServletResponse res)
                || !"POST".equals(req.getMethod())
                || !req.getRequestURI().equals(req.getContextPath() + "/device/assets")) {
            chain.doFilter(request, response);
            return;
        }

        long length = req.getContentLengthLong();
        if (length < 0) {
            reject(res, 411, "LENGTH_REQUIRED");
        } else if (length > maxBytes) {
            reject(res, 413, "BODY_TOO_LARGE");
        } else if (!isJson(req.getContentType())) {
            reject(res, 415, "UNSUPPORTED_MEDIA_TYPE");
        } else if (!permits.tryAcquire()) {
            res.setHeader(HttpHeaders.RETRY_AFTER, "5");
            reject(res, 429, "BUSY");
        } else {
            try {
                chain.doFilter(request, response);
            } finally {
                permits.release();
            }
        }
    }

    private static boolean isJson(String header) {
        if (header == null) return false;
        try {
            var type = MediaType.parseMediaType(header);
            return "application".equalsIgnoreCase(type.getType()) && "json".equalsIgnoreCase(type.getSubtype());
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(response.getOutputStream(), ResultUtils.error(status * 100, code));
    }
}
