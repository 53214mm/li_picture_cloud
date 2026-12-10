package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.List;

/** 看同类：只由判定协调任务写。matches 按"判出先后"只追加。 */
public record JudgeProgress(State state, int judgedBatches, int emptyRun, int failedBatches, List<Match> matches, Instant updatedAt) {
    public enum State { RUNNING, DONE, FAILED }
    public record Match(long assetId, String reason) { }
}
