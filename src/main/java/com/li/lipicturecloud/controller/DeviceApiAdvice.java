package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.device.DeviceApiException;
import com.li.lipicturecloud.common.BaseResponse;
import com.li.lipicturecloud.common.ResultUtils;
import com.li.lipicturecloud.exception.BusinessException;
import com.li.lipicturecloud.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
@RestControllerAdvice(assignableTypes = {DevicePairingController.class, DeviceController.class, DeviceManageController.class})
public class DeviceApiAdvice {
    @ExceptionHandler(DeviceApiException.class)
    public ResponseEntity<BaseResponse<?>> handle(DeviceApiException error) {
        if (error.retryAfterSeconds() != null) {
            log.info("device_api_error code={}", error.code());
            return ResponseEntity.status(error.status())
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .header("Retry-After", error.retryAfterSeconds().toString())
                    .body(ResultUtils.error(error.status().value() * 100, error.code()));
        }
        return reject(error.status(), error.code());
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<BaseResponse<?>> business(BusinessException error) {
        if (error.getCode() == ErrorCode.NOT_LOGIN_ERROR.getCode())
            return reject(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN");
        return reject(HttpStatus.BAD_REQUEST, "DEVICE_REQUEST_FAILED");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<BaseResponse<?>> malformed(jakarta.servlet.http.HttpServletRequest request) {
        if (request.getRequestURI().startsWith(request.getContextPath() + "/device/assets"))
            return reject(HttpStatus.BAD_REQUEST, "BAD_UPLOAD");
        return reject(HttpStatus.BAD_REQUEST, "BAD_REQUEST");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<BaseResponse<?>> internal(Exception error) {
        log.warn("device_api_error code=INTERNAL exception={}", error.getClass().getSimpleName());
        return errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL");
    }

    private ResponseEntity<BaseResponse<?>> reject(HttpStatus status, String code) {
        log.info("device_api_error code={}", code);
        return errorResponse(status, code);
    }

    private ResponseEntity<BaseResponse<?>> errorResponse(HttpStatus status, String code) {
        return ResponseEntity.status(status).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(ResultUtils.error(status.value() * 100, code));
    }
}
