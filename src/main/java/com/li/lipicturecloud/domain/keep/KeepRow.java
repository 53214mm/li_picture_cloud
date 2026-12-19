package com.li.lipicturecloud.domain.keep;

/** 一个不可变的索引版本。rev 只用于判等和稳定翻页。 */
public record KeepRow(long keepId, long rev) { }
