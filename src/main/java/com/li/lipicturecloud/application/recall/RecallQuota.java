package com.li.lipicturecloud.application.recall;

public interface RecallQuota {
    /** 固定本次领取日，确保请求跨上海零点时仍退回原扣费键。 */
    RecallQuota forCurrentDay();
    boolean tryAcquire(Kind kind, long userId);
    void release(Kind kind, long userId);
    enum Kind { UNDERSTAND, SEARCH }
}
