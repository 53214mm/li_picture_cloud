package com.li.lipicturecloud.infrastructure.persistence.device;

import com.li.lipicturecloud.application.device.DeviceCleanupJob;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.*;

public final class PgDeviceIndexSweeper implements DeviceCleanupJob.Segments {
    private final NamedParameterJdbcTemplate pg;

    public PgDeviceIndexSweeper(JdbcTemplate jdbc) {
        this.pg = new NamedParameterJdbcTemplate(jdbc);
    }

    @Override public List<Long> page(long afterId, int limit) {
        return pg.queryForList("""
                SELECT segment_id FROM recall_segment_index
                WHERE origin='DEVICE' AND segment_id > :after
                ORDER BY segment_id LIMIT :size
                """, Map.of("after", afterId, "size", limit), Long.class);
    }

    @Override public Set<Long> existing(List<Long> ids) {
        if (ids.isEmpty()) return Set.of();
        return Set.copyOf(pg.queryForList("""
                SELECT segment_id FROM recall_segment_index WHERE origin='DEVICE' AND segment_id IN (:ids)
                """, Map.of("ids", ids), Long.class));
    }
}
