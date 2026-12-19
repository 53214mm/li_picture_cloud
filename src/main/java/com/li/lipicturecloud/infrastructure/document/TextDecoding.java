package com.li.lipicturecloud.infrastructure.document;

import com.li.lipicturecloud.infrastructure.document.TextDocumentReader.InvalidTextDocumentException;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** UTF-8 / UTF-8 BOM / GBK 识别，失败就拒绝，不猜（需求038 D-06，侦查 §5）。 */
final class TextDecoding {
    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private TextDecoding() { }

    /** 规则：UTF-16 BOM 或任意位置的 NUL → UNSUPPORTED_ENCODING；UTF-8 BOM 开头就只按 UTF-8 严格解，解不开即 UNKNOWN_ENCODING；
     *  无 BOM 先按 UTF-8 严格解，失败再按 GBK 严格解并要求常用汉字占比 ≥95%。无 BOM 且字节恰好也是合法 UTF-8 的其他编码
     *  （例如只含少量汉字的 UTF-16LE）无法区分，只承诺上述规则能判断的范围（D-06）。 */
    static String decode(Path file, int maxChars) throws IOException {
        byte[] head = head(file, 4);
        if (head.length >= 2 && ((head[0] == (byte) 0xFF && head[1] == (byte) 0xFE) || (head[0] == (byte) 0xFE && head[1] == (byte) 0xFF))) {
            throw new InvalidTextDocumentException("UNSUPPORTED_ENCODING");
        }
        boolean bom = startsWith(head, UTF8_BOM);
        String utf8 = strict(file, bom ? 3 : 0, StandardCharsets.UTF_8, maxChars);
        if (utf8 != null) return utf8;
        if (bom) throw new InvalidTextDocumentException("UNKNOWN_ENCODING");     // 声明了 UTF-8 却解不开，不再按 GBK 猜
        String gbk = strict(file, 0, Charset.forName("GBK"), maxChars);
        if (gbk == null || !mostlyCommonChinese(gbk)) throw new InvalidTextDocumentException("UNKNOWN_ENCODING");
        return gbk;
    }

    /** 严格解码，遇到非法字节返回 null；读到 NUL（任意位置）即拒绝。原始字符超过 2 倍上限直接按超字数拒绝，不整份读进内存。 */
    private static String strict(Path file, int skip, Charset charset, int maxChars) throws IOException {
        var decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        long cap = 2L * maxChars;
        try (var in = Files.newInputStream(file)) {
            in.skipNBytes(skip);
            var reader = new InputStreamReader(in, decoder);
            var out = new StringBuilder();
            long count = 0;
            char[] buffer = new char[8192];
            for (int n; (n = reader.read(buffer)) > 0; ) {
                for (int i = 0; i < n; i++) if (buffer[i] == 0) throw new InvalidTextDocumentException("UNSUPPORTED_ENCODING");
                out.append(buffer, 0, n);
                count += Character.codePointCount(buffer, 0, n);
                if (Character.isLowSurrogate(buffer[0])) count--; // 代理对跨缓冲区，高代理已计过
                if (count > cap) throw new InvalidTextDocumentException("TOO_MANY_CHARS");
            }
            return out.toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** 非 ASCII 字符里至少 95% 在 GB2312 内，才认为是 GBK 中文；否则多半是别的编码被硬解。 */
    private static boolean mostlyCommonChinese(String text) {
        var gb2312 = Charset.forName("GB2312").newEncoder();
        long nonAscii = 0, common = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c <= 0x7F) continue;
            nonAscii++;
            if (gb2312.canEncode(c)) common++;
        }
        return nonAscii == 0 || common * 100 >= nonAscii * 95;
    }

    static byte[] head(Path file, int n) throws IOException {
        try (var in = Files.newInputStream(file)) { return in.readNBytes(n); }
    }

    static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if (data[i] != prefix[i]) return false;
        return true;
    }
}
