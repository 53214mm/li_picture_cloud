package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.IntentModel;
import com.li.lipicturecloud.application.recall.UnderstandingModel.RetryableException;
import java.util.Locale;

public class DashScopeIntentClient implements IntentModel {
    static final String PROMPT_VERSION = "intent-v1";
    static final String INTENT_PROMPT = """
            用户在自己的图片里找图，说法是：「%s」
            判断用户想要的是"某一张特定的图"（one）还是"一类图，想多看几张"（many）。说法里有"一个/那张/某个具体内容"更像 one；只说了类别更像 many。拿不准就回答 unsure。
            只输出 JSON：{"mode": "one|many|unsure"}""";

    private final DashScopeChatCaller caller;
    private final String model;

    public DashScopeIntentClient(DashScopeChatCaller caller, String model) {
        this.caller = caller;
        this.model = model;
    }

    @Override
    public Result classify(String query) {
        try {
            var reply = caller.chat(model, INTENT_PROMPT.formatted(query), 50);
            var intent = switch (reply.content().path("mode").asText("").strip().toLowerCase(Locale.ROOT)) {
                case "one" -> Intent.ONE;
                case "many" -> Intent.MANY;
                default -> Intent.UNSURE;
            };
            return new Result(intent, model, reply.inputTokens(), reply.outputTokens());
        } catch (RetryableException e) {
            if (!"PARSE_ERROR".equals(e.code())) throw e;
            return new Result(Intent.UNSURE, model, 0, 0);
        }
    }
}
