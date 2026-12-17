package com.li.lipicturecloud.application.recall;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

@FunctionalInterface
public interface DeviceSourceLookup {
    /** 仅返回存在且未撤销的来源，暂停或暂时离线仍可查。 */
    Set<Long> liveSources(Collection<Long> sourceIds);

    interface Detailed extends DeviceSourceLookup {
        Map<Long, DeviceSourceView> describe(long userId, Collection<Long> sourceIds);
    }
}
