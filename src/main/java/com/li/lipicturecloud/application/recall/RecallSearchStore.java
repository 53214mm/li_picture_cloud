package com.li.lipicturecloud.application.recall;

import java.util.Optional;

public interface RecallSearchStore {
    void save(RecallSearch search);
    Optional<RecallSearch> find(String id);
}
