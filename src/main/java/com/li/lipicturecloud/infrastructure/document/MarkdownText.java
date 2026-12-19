package com.li.lipicturecloud.infrastructure.document;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Markdown 只认 ATX 标题、围栏代码块、列表项和空行分段（需求038 D-06）。原文不转 HTML。 */
final class MarkdownText {
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})");
    private static final Pattern ATX = Pattern.compile("^ {0,3}(#{1,6})(?:[ \\t]+|$)");
    private static final Pattern ITEM = Pattern.compile("^\\s*(?:[-*+]|\\d{1,9}[.)])\\s+");

    private MarkdownText() { }

    static void read(String source, BlockCollector out) {
        var paragraph = new StringBuilder();
        StringBuilder code = null;
        String fence = null;
        for (String line : source.split("\\r\\n|\\r|\\n", -1)) {
            if (code != null) {
                if (closes(line, fence)) { out.code(code.toString()); code = null; fence = null; }
                else code.append(line).append('\n');
                continue;
            }
            Matcher f = FENCE.matcher(line);
            if (f.find()) { flush(paragraph, out); fence = f.group(1); code = new StringBuilder(); continue; }
            Matcher h = ATX.matcher(line);
            if (h.find()) {
                flush(paragraph, out);
                String title = line.substring(h.end()).stripTrailing();
                int end = title.length();
                while (end > 0 && title.charAt(end - 1) == '#') end--;
                if (end == 0 || Character.isWhitespace(title.charAt(end - 1))) title = title.substring(0, end);
                out.heading(h.group(1).length(), title);
                continue;
            }
            if (line.isBlank() || separator(line)) { flush(paragraph, out); continue; }
            if (ITEM.matcher(line).find()) flush(paragraph, out);           // 每个列表项单独成块
            if (!paragraph.isEmpty()) paragraph.append('\n');
            paragraph.append(line.strip());
        }
        if (code != null) out.code(code.toString());                         // 没闭合的代码块按代码块收尾
        flush(paragraph, out);
    }

    private static boolean closes(String line, String fence) {
        Matcher match = FENCE.matcher(line);
        return match.find() && match.group(1).startsWith(fence) && line.substring(match.end()).isBlank();
    }

    // 分隔线可能很长，用一次扫描避免重复分组占满 Java 调用栈。
    private static boolean separator(String line) {
        int start = 0;
        while (start < line.length() && line.charAt(start) == ' ') start++;
        if (start > 3 || start == line.length() || "-*_".indexOf(line.charAt(start)) < 0) return false;
        int count = 0;
        for (int i = start; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == line.charAt(start)) count++;
            else if (c != ' ' && c != '\t') return false;
        }
        return count >= 3;
    }

    private static void flush(StringBuilder paragraph, BlockCollector out) {
        if (paragraph.isEmpty()) return;
        out.paragraph(paragraph.toString());
        paragraph.setLength(0);
    }
}
