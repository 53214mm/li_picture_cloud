package com.li.lipicturecloud.application.device;

import org.springframework.http.HttpStatus;

public final class DeviceApiException extends RuntimeException {
    private final HttpStatus status;
    public DeviceApiException(HttpStatus status, String code) {
        super(code);
        this.status = status;
    }
    public HttpStatus status() { return status; }
    public String code() { return getMessage(); }
}
