package com.li.lipicturecloud.application.workspace;

import java.util.List;

/** complete 只保证可读范围和原件数完整。分类查询失效时四个分类数一起返回 null。 */
public record WorkspaceSummary(boolean complete, boolean recallEnabled, List<Space> spaces) {
    public record Space(String spaceId, String group, boolean canUpload, Integer originals,
                        Integer ready, Integer preparing, Integer failed, Integer unclassified) {}
}
