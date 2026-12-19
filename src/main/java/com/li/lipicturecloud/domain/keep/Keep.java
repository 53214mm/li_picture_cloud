package com.li.lipicturecloud.domain.keep;

import java.time.Instant;

public record Keep(long id, long userId, long assetId, String queryText, String note, long rev, Instant keptAt) {
    @Override public String toString() { return "Keep[id=" + id + "]"; }
}
