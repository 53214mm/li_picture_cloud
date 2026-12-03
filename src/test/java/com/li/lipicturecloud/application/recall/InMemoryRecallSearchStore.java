package com.li.lipicturecloud.application.recall;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

class InMemoryRecallSearchStore implements RecallSearchStore {
    final Map<String, RecallSearch> sessions = new ConcurrentHashMap<>();
    final Map<String, PickResult> picks = new ConcurrentHashMap<>();
    final Map<String, JudgeProgress> judges = new ConcurrentHashMap<>();
    final Set<String> started = ConcurrentHashMap.newKeySet();

    public void save(RecallSearch search) { sessions.put(search.id(), search); }
    public Optional<RecallSearch> find(String id) { return Optional.ofNullable(sessions.get(id)); }
    public boolean tryStart(String id, String part) { return started.add(id + ":" + part); }
    public void savePick(String id, PickResult pick) { picks.put(id, pick); }
    public Optional<PickResult> findPick(String id) { return Optional.ofNullable(picks.get(id)); }
    public void saveJudge(String id, JudgeProgress judge) { judges.put(id, judge); }
    public Optional<JudgeProgress> findJudge(String id) { return Optional.ofNullable(judges.get(id)); }
}
