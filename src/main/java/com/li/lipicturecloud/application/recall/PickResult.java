package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.List;

/** 找一张：只由挑选任务写。 */
public record PickResult(State state, List<PickModel.Pick> picks, String note, Instant updatedAt) {
    public enum State { RUNNING, DONE, TIMED_OUT, FAILED }
}
