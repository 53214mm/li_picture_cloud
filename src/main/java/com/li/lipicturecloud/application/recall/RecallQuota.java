package com.li.lipicturecloud.application.recall;

public interface RecallQuota {
    boolean tryAcquire(Kind kind, long userId);
    enum Kind { UNDERSTAND, SEARCH }
}
