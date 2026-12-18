package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Understanding;
import java.time.Instant;
import java.util.List;

public interface PickModel {
    Result pick(String query, List<Candidate> candidates);   // candidates 最多 20 条，编号从 1 开始
    record Candidate(int number, Instant capturedAt, Understanding understanding, boolean document, boolean textDocument) {
        public Candidate(int number, Instant capturedAt, Understanding understanding, boolean document) {
            this(number, capturedAt, understanding, document, false);
        }
        public Candidate(int number, Instant capturedAt, Understanding understanding) {
            this(number, capturedAt, understanding, false, false);
        }
    }
    record Pick(int number, String reason) { }
    record Result(List<Pick> picks, String note, String model, long inputTokens, long outputTokens) { }
}
