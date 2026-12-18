package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.PickModel;
import com.li.lipicturecloud.domain.recall.Understanding;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

public class DashScopePickClient implements PickModel {
    static final String PROMPT_VERSION = "pick-v2";
    static final String DOCUMENT_PROMPT_VERSION = "pick-v2-doc1";
    static final String TEXT_PROMPT_VERSION = "pick-v2-text1";
    static final String TEXT_HINT = "\n有些候选是用户 Word、Markdown 或文本文件里的一段原文，它们的「说明」以「Word 文档《文件名》」「Markdown 文档《文件名》」或「文本文件《文件名》」开头，后面可能带「所在标题」。"
            + "提到这些候选时说文档名和原文内容，不要称为图片，也不要说第几页；没有找到时，note 说没有找到相符的内容。";
    static final String DOCUMENT_HINT = "\n有些候选是用户 PDF 文档里的某一页，它们的「说明」以「PDF 文档《文件名》第 N 页」开头。"
            + "提到这些候选时说文档和第几页，不要称为图片；没有找到时，note 说没有找到相符的内容，不要说没有找到图片。";
    static final String PICK_PROMPT = """
            你是绫页，在帮用户从他自己的图片里找图。用户只记得一个模糊的印象：
            「%s」

            下面是检索出来的候选图片，每张都有编号、时间、软件、画面特征、一句话说明和图中文字摘录（文字可能有识别错误）。
            请挑出最符合的图，最多 3 张，按符合程度从高到低排列；只有一张有把握就只给一张。每张用一句话说明它符合哪一点（例如"黑色终端里有 Communications link failure 报错"），理由要能和图或图中文字对得上。
            理由和 note 只能写候选信息里出现过的内容；「软件」为空的候选不是截图，不要称为截图或说它来自某个软件。
            如果没有一张真正符合，就返回空列表，并在 note 里直说没找到，不要硬凑。%s
            只输出 JSON：{"picks": [{"id": 编号, "reason": "理由"}], "note": "给用户的一句话"}

            候选：
            %s""";
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));
    private final DashScopeChatCaller caller;
    private final String model;
    public DashScopePickClient(DashScopeChatCaller caller,String model) {this.caller=caller;this.model=model;}

    @Override public Result pick(String query,List<Candidate> candidates) {
        var supplied=candidates.stream().limit(20).toList();
        String lines=supplied.stream().map(this::line).collect(Collectors.joining("\n"));
        boolean hasPdf = supplied.stream().anyMatch(c -> c.document() && !c.textDocument());
        boolean hasText = supplied.stream().anyMatch(Candidate::textDocument);
        String hint = (hasPdf ? DOCUMENT_HINT : "") + (hasText ? TEXT_HINT : "");
        var reply = caller.chat(model, PICK_PROMPT.formatted(query, hint, lines), 1200);
        var raw=reply.content().path("picks");
        if(!raw.isArray()) throw new IllegalStateException("PICK_PARSE_ERROR");
        Set<Integer> valid=supplied.stream().map(Candidate::number).collect(Collectors.toSet());
        Map<Integer,Pick> chosen=new LinkedHashMap<>();
        for (var item:raw) {
            var id=item.path("id");
            if (!id.isIntegralNumber() || !id.canConvertToInt() || !valid.contains(id.asInt())) continue;
            String reason=item.path("reason").asText("").strip();
            if (reason.isEmpty()) continue;
            chosen.putIfAbsent(id.asInt(),new Pick(id.asInt(),reason));
            if (chosen.size()==3) break;
        }
        return new Result(List.copyOf(chosen.values()),reply.content().path("note").asText(""),model,
                reply.inputTokens(),reply.outputTokens());
    }

    private String line(Candidate c) {
        Understanding u=c.understanding();
        String text=u.text();
        if(text.codePointCount(0,text.length())>400) text=text.substring(0,text.offsetByCodePoints(0,400));
        return "[%d] %s｜软件：%s｜画面：%s｜说明：%s｜文字：%s".formatted(c.number(),TIME.format(c.capturedAt()),
                singleLine(u.app()),singleLine(u.visual()),singleLine(u.summary()),singleLine(text));
    }

    private String singleLine(String s) { return s.replace('\n',' ').replace('\r',' '); }
}
