package com.li.lipicturecloud.application.recall;

public interface IntentModel {
    Result classify(String query);
    enum Intent { ONE, MANY, UNSURE }
    record Result(Intent intent, String model, long inputTokens, long outputTokens) { }
}
