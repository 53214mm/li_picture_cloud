package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.JudgeModel;
import com.li.lipicturecloud.application.recall.UnderstandingModel.RetryableException;
import java.util.*;
import java.util.stream.Collectors;

public class DashScopeJudgeClient implements JudgeModel {
    static final String PROMPT_VERSION = "judge-v1";
    static final String DOCUMENT_PROMPT_VERSION = "judge-v1-doc1";
    static final String TEXT_PROMPT_VERSION = "judge-v1-text1";
    static final String TEXT_HINT = "\n有些候选是用户 Word、Markdown 或文本文件里的一段原文，它们的「说明」以「Word 文档《文件名》」「Markdown 文档《文件名》」或「文本文件《文件名》」开头；"
            + "这些候选的理由要写成原文里的内容（例如\"原文提到……\"），不要写\"图中\"\"图片\"，也不要写页码。";
    static final String DOCUMENT_HINT = "\n有些候选是用户 PDF 文档里的某一页，它们的「说明」以「PDF 文档《文件名》第 N 页」开头；"
            + "这些候选的理由要写成文档或原文里的内容（例如\"原文提到……\"），不要写\"图中\"\"图片\"。";
    static final String JUDGE_PROMPT = """
            你是绫页，在帮用户从他自己的图片里找"一类"图。用户的说法：
            「%s」
            下面每张候选都有编号、软件、画面、说明和图中文字摘录（文字可能有识别错误）。逐张判断它是否属于用户要的这一类：
            - 说法里提到的软件、网站或游戏，可以放宽到同一家族（例如说微信，企业微信也算）；
            - 但说法的核心内容必须能在这张图里看到：图里要真的有用户说的那种东西或那件事，只是同一个领域、或者恰好出现了同样的字眼，不算；
            - 拿不准的不算。
            对符合的每一张，用一句不超过 20 个字的话说明理由，理由只能写候选信息里出现过的内容。%s
            只输出 JSON：{"match": [{"id": 编号, "reason": "理由"}]}

            候选：
            %s""";

    private final DashScopeChatCaller caller;
    private final String model;

    public DashScopeJudgeClient(DashScopeChatCaller caller, String model) {
        this.caller = caller;
        this.model = model;
    }

    @Override
    public Result judge(String query, List<Candidate> candidates) {
        var batch = candidates.stream().limit(20).toList();
        String lines = batch.stream().map(this::line).collect(Collectors.joining("\n"));
        boolean hasPdf = batch.stream().anyMatch(c -> c.document() && !c.textDocument());
        boolean hasText = batch.stream().anyMatch(Candidate::textDocument);
        String hint = (hasPdf ? DOCUMENT_HINT : "") + (hasText ? TEXT_HINT : "");
        var reply = caller.chat(model, JUDGE_PROMPT.formatted(query, hint, lines), 1200);
        var entries = reply.content().path("match");
        if (!entries.isArray()) throw new RetryableException("PARSE_ERROR");
        var valid = batch.stream().map(Candidate::number).collect(Collectors.toSet());
        var matches = new LinkedHashMap<Integer, Match>();
        for (var entry : entries) {
            var id = entry.isObject() ? entry.path("id") : entry;
            if (!id.isIntegralNumber() || !id.canConvertToInt() || !valid.contains(id.intValue())) continue;
            String reason = "";
            if (entry.isObject()) {
                if (!entry.path("reason").isTextual()) continue;
                reason = cut(entry.path("reason").textValue().strip(), 30);
                if (reason.isBlank()) continue;
            }
            matches.putIfAbsent(id.intValue(), new Match(id.intValue(), reason));
        }
        return new Result(List.copyOf(matches.values()), model, reply.inputTokens(), reply.outputTokens());
    }

    private String line(Candidate candidate) {
        var u = candidate.understanding();
        return "[%d] 软件：%s｜画面：%s｜说明：%s｜文字：%s"
                .formatted(candidate.number(), u.app(), u.visual(), u.summary(), cut(u.text(), 300))
                .replaceAll("\\R", " ");
    }

    private static String cut(String text, int limit) {
        return text.codePointCount(0, text.length()) > limit ? text.substring(0, text.offsetByCodePoints(0, limit)) : text;
    }
}
