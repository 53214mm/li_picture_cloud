package com.li.lipicturecloud.infrastructure.document;

/** 结构化正文的一块。no 从 1 起全文连续（标题也占号），与阅读视图元素 id「b{no}」一致（需求038 D-04）。
 *  type：h 标题（level 1～6）、p 段落、code 代码块（level 为 0）。text 内不含连续换行，也不以换行开头或结尾。
 *  joined：本块是上一块所在原文段落超长切开后的后续部分（D-17），阅读视图接排显示，切段时带上一块末尾作前导。 */
public record TextBlock(int no, String type, int level, String text, boolean joined) {
    public TextBlock(int no, String type, int level, String text) { this(no, type, level, text, false); }
    public boolean heading() { return "h".equals(type); }
}
