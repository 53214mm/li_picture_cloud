package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;

public class DisabledRecallAssets implements RecallAssets {
    @Override public void pictureStored(long id,Long space,long owner,Instant captured,Integer width,Integer height,boolean replaced) {}
    @Override public void pictureRemoved(long id) {}
    @Override public void spaceRemoved(long id) {}
    @Override public Map<Long,String> statusByPictureIds(Collection<Long> ids) { return Map.of(); }
    @Override public boolean retry(long id) { return false; }
}
