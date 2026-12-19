package com.li.lipicturecloud.infrastructure.document;

import java.util.List;

public record TextDocument(DocumentFormat format, List<TextBlock> blocks) {
    public TextDocument { blocks = List.copyOf(blocks); }
}
