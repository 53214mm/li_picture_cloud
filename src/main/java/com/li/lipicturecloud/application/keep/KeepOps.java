package com.li.lipicturecloud.application.keep;

public interface KeepOps {
    enum Outcome { COMMITTED, ROLLED_BACK, UNKNOWN }
    void reserve(KeepOp op);
    void settle(KeepOp op);
    Outcome outcome(KeepOp op);
    void release(KeepOp op);
}
