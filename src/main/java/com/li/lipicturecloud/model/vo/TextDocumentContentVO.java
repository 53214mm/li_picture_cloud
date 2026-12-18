package com.li.lipicturecloud.model.vo;

import com.li.lipicturecloud.infrastructure.document.TextBlock;
import java.util.List;

/** GET /document/{id}/content 的返回：块序号 no 与找回结果的 blockNo 一致。 */
public record TextDocumentContentVO(Long id, String name, String format, List<TextBlock> blocks) { }
