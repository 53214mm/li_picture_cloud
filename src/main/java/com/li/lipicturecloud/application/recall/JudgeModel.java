package com.li.lipicturecloud.application.recall;

import java.util.List;
import com.li.lipicturecloud.domain.recall.Understanding;

public interface JudgeModel {
    /** candidates 最多 20 条，编号从 1 开始。 */
    Result judge(String query, List<Candidate> candidates);
    record Candidate(int number, Understanding understanding, boolean document) {
        public Candidate(int number, Understanding understanding) {
            this(number, understanding, false);
        }
    }
    record Match(int number, String reason) { }
    record Result(List<Match> matches, String model, long inputTokens, long outputTokens) { }
}
