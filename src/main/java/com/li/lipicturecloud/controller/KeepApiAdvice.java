package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.keep.KeepApiException;
import com.li.lipicturecloud.common.BaseResponse;
import com.li.lipicturecloud.exception.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name={"app.device.enabled","app.recall.enabled"},havingValue="true")
@RestControllerAdvice(assignableTypes=KeepController.class)
public class KeepApiAdvice {
    @ExceptionHandler(Exception.class)
    public ResponseEntity<BaseResponse<?>> handle(Exception error) {
        var failure=switch (error) {
            case KeepApiException e -> e;
            case BusinessException e when e.getCode()==ErrorCode.NOT_LOGIN_ERROR.getCode() ->
                    new KeepApiException(401,"NOT_LOGGED_IN");
            case DataAccessException ignored -> KeepApiException.retry();
            default -> new KeepApiException(500,"INTERNAL");
        };
        log.info("keep_api_error code={} exception={}",failure.getStatus(),error.getClass().getSimpleName());
        return ResponseEntity.status(failure.getStatus()).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(new BaseResponse<>(failure.getStatus()*100,failure.getMessage(),failure.getCurrent()));
    }
}
