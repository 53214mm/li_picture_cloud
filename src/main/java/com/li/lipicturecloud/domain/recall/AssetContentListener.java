package com.li.lipicturecloud.domain.recall;

import java.util.Collection;

/** 删除或换图时由持有素材行锁的事务调用。监听失败必须回滚素材变更。 */
@FunctionalInterface
public interface AssetContentListener {
    void contentGone(Collection<Long> assetIds);
}
