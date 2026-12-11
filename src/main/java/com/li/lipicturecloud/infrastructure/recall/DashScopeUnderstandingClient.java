package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.UnderstandingModel;
import com.li.lipicturecloud.domain.recall.Understanding;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

public class DashScopeUnderstandingClient implements UnderstandingModel {
    static final String PROMPT_VERSION = "full-v2";
    static final String FULL_PROMPT = """
            这是一张用户上传的图片，可能是电脑或手机截图，也可能是照片、插画、设计稿或其他图像。只输出一个 JSON 对象，不要输出任何其他内容。字段：
            text：图中能看清的全部文字，大致按从上到下的顺序原样抄写；重复的菜单、按钮可以省略；最多 1500 字。
            app：截图里是什么软件或网站，例如 IntelliJ IDEA、Chrome 里的 GitHub、微信、DataGrip、终端。不是截图的图片（照片、插画、设计稿、海报等）写空字符串。
            visual：画面特征，例如深色还是浅色背景、主要颜色、有没有弹窗、红色报错、图表、照片、插画、二维码等。
            summary：用一句中文说明这张图是什么、展示了什么；不是截图就不要称为截图。
            keywords：5 到 10 个便于检索的关键词，中英文都可以。""";

    private final DashScopeChatCaller caller;
    private final String model;

    public DashScopeUnderstandingClient(DashScopeChatCaller caller, String model) {
        this.caller = caller;
        this.model = model;
    }

    @Override
    public Result understand(byte[] jpeg) {
        return understand(jpeg, UnaryOperator.identity());
    }

    @Override
    public Result understandPdfPage(byte[] jpeg) {
        return understand(jpeg, DashScopeUnderstandingClient::escapeStringLineBreaks);
    }

    private Result understand(byte[] jpeg, UnaryOperator<String> prepareModelJson) {
        String image = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg);
        var reply = caller.chat(model, List.of(Map.of("type","image_url","image_url",Map.of("url",image)),
                Map.of("type","text","text",FULL_PROMPT)),4500,prepareModelJson);
        var u = reply.content();
        List<String> keywords = new ArrayList<>();
        if (u.path("keywords").isArray()) u.path("keywords").forEach(k -> keywords.add(k.asText("")));
        else keywords.addAll(Arrays.asList(u.path("keywords").asText("").split("[,，、]")));
        return new Result(new Understanding(u.path("text").asText(""),u.path("app").asText(""),
                u.path("visual").asText(""),u.path("summary").asText(""),keywords),
                model,PROMPT_VERSION,reply.inputTokens(),reply.outputTokens());
    }

    /** Some scanned pages return literal line endings inside JSON strings. Leave every other token to Jackson. */
    private static String escapeStringLineBreaks(String json) {
        StringBuilder out = new StringBuilder(json.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString && (c == '\n' || c == '\r')) {
                // 单个反斜杠后若直接出现换行，复用已有的转义引导符。
                if (!escaped) out.append('\\');
                out.append(c == '\n' ? 'n' : 'r');
                escaped = false;
                continue;
            }
            if (escaped) {
                escaped = false;
            } else if (inString && c == '\\') {
                escaped = true;
            } else if (c == '"') {
                inString = !inString;
            }
            out.append(c);
        }
        return out.toString();
    }
}
