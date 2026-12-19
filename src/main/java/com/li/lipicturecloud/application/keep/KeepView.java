package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.domain.keep.Keep;
import java.time.Instant;

public record KeepView(String assetId,String queryText,Instant keptAt,String note,String rev) {
    public static KeepView of(Keep k) {
        return new KeepView(Long.toString(k.assetId()),k.queryText(),k.keptAt(),k.note(),Long.toString(k.rev()));
    }
    @Override public String toString() { return "KeepView[assetId="+assetId+"]"; }
}
