package com.li.lipicturecloud.application.device;

import org.springframework.http.HttpStatus;

public final class DeviceApiException extends RuntimeException {
    private final HttpStatus status;
    private final Long retryAfterSeconds;
    public DeviceApiException(HttpStatus status, String code) {
        this(status, code, null);
    }
    public DeviceApiException(HttpStatus status, String code, Long retryAfterSeconds) {
        super(code);
        this.status = status;
        this.retryAfterSeconds = retryAfterSeconds;
    }
    public Long retryAfterSeconds() { return retryAfterSeconds; }
    public HttpStatus status() { return status; }
    public String code() { return getMessage(); }
}
