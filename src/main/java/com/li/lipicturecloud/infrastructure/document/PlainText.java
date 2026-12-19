package com.li.lipicturecloud.infrastructure.document;

/** TXT：每个非空行是一段（需求038 D-06）。 */
final class PlainText {
    private PlainText() { }
    static void read(String text, BlockCollector out) {
        for (String line : text.split("\\r\\n|\\r|\\n", -1)) out.paragraph(line);   // 空行 normalize 后为空，自动跳过
    }
}
