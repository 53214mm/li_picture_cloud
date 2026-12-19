package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.application.keep.KeepCleanupQueue;
import com.li.lipicturecloud.domain.keep.KeepRow;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.sql.Timestamp;
import java.util.*;

@RequiredArgsConstructor
public class MybatisKeepCleanupQueue implements KeepCleanupQueue {
    private final JdbcTemplate db;
    private final Clock clock;

    @Override @Transactional(propagation=Propagation.MANDATORY)
    public void add(Collection<KeepRow> rows) {
        if (rows.isEmpty()) return;
        var at=Timestamp.from(clock.instant());
        db.batchUpdate("INSERT INTO keep_cleanup(keepId,rev,nextAttemptAt) VALUES(?,?,?) ON DUPLICATE KEY UPDATE attempts=attempts",
                rows,500,(stmt,row) -> {
                    stmt.setLong(1,row.keepId());
                    stmt.setLong(2,row.rev());
                    stmt.setTimestamp(3,at);
                });
    }

    @Override public List<KeepRow> due(Instant now,int limit) {
        return db.query("SELECT keepId,rev FROM keep_cleanup WHERE nextAttemptAt<=? ORDER BY nextAttemptAt,keepId,rev LIMIT ?",
                (rs,n) -> new KeepRow(rs.getLong(1),rs.getLong(2)),Timestamp.from(now),limit);
    }

    @Override public int attempts(KeepRow row) {
        return db.queryForObject("SELECT attempts FROM keep_cleanup WHERE keepId=? AND rev=?",Integer.class,row.keepId(),row.rev());
    }

    @Override @Transactional(propagation=Propagation.MANDATORY)
    public void done(KeepRow row) {
        db.update("DELETE FROM keep_cleanup WHERE keepId=? AND rev=?",row.keepId(),row.rev());
    }

    @Override public void retryLater(KeepRow row,Instant at) {
        db.update("UPDATE keep_cleanup SET attempts=attempts+1,nextAttemptAt=? WHERE keepId=? AND rev=?",
                Timestamp.from(at),row.keepId(),row.rev());
    }
}
