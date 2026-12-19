package com.li.lipicturecloud.application.keep;

import lombok.Getter;

@Getter
public class KeepApiException extends RuntimeException {
    private final int status;
    private final KeepView current;
    public KeepApiException(int status, String code) {
        this(status,code,null);
    }
    public KeepApiException(int status, String code, KeepView current) {
        super(code);
        this.status = status;
        this.current = current;
    }
    public static KeepApiException retry() { return new KeepApiException(503,"RETRY_LATER"); }
    public static KeepApiException bad() { return new KeepApiException(400,"BAD_REQUEST"); }
    public static KeepApiException missing() { return new KeepApiException(404,"NOT_FOUND"); }
    public static KeepApiException conflict() { return new KeepApiException(409,"KEEP_CHANGED"); }
}
