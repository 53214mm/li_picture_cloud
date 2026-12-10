package com.li.lipicturecloud.application.recall;

import java.util.Optional;

public interface RecallSearchStore {
    void save(RecallSearch search);
    Optional<RecallSearch> find(String id);
    /** 某一部分（"pick" / "judge"）只能启动一次：第一次返回 true，之后返回 false。 */
    boolean tryStart(String searchId, String part);
    void savePick(String searchId, PickResult pick);
    Optional<PickResult> findPick(String searchId);
    void saveJudge(String searchId, JudgeProgress progress);
    Optional<JudgeProgress> findJudge(String searchId);
}
