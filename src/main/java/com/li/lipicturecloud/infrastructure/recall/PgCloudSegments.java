package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.CloudSegmentSweeper;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.List;

public final class PgCloudSegments implements CloudSegmentSweeper.Segments {
    private final JdbcTemplate jdbc;

    public PgCloudSegments(DataSource pool) {
        jdbc = new JdbcTemplate(pool);
        jdbc.setQueryTimeout(5);
    }

    @Override public List<Long> page(long afterId, int limit) {
        return jdbc.queryForList("""
                SELECT segment_id FROM recall_segment_index
                WHERE origin = 'CLOUD' AND segment_id > ? ORDER BY segment_id LIMIT ?
                """, Long.class, afterId, limit);
    }
}
