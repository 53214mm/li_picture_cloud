package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import java.time.*;

public record KeepOp(long id, long userId, LocalDate day) {
    public static KeepOp start(long userId, Clock clock) {
        return new KeepOp(IdWorker.getId(), userId, LocalDate.ofInstant(clock.instant(),ZoneId.of("Asia/Shanghai")));
    }
}
