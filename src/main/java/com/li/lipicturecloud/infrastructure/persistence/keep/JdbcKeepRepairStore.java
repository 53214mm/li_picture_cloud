package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.application.keep.KeepRepairStore;
import com.li.lipicturecloud.domain.keep.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

@RequiredArgsConstructor
public class JdbcKeepRepairStore implements KeepRepairStore {
    private final JdbcTemplate db;

    @Override public Map<Scan,KeepRow> cursors() {
        var result = new EnumMap<Scan,KeepRow>(Scan.class);
        db.query("SELECT name,keepId,rev FROM keep_repair_cursor WHERE name IN ('STALE','MISSING')", rs -> {
            result.put(Scan.valueOf(rs.getString(1)), new KeepRow(rs.getLong(2),rs.getLong(3)));
        });
        return result;
    }

    @Override public void startNextRound() {
        db.update("DELETE FROM keep_repair_cursor WHERE name IN ('STALE','MISSING') AND keepId=0 AND rev=0");
    }

    @Override public void advance(Scan scan, KeepRow cursor) {
        db.update("""
                INSERT INTO keep_repair_cursor(name,keepId,rev) VALUES(?,?,?)
                ON DUPLICATE KEY UPDATE keepId=?,rev=?
                """,scan.name(),cursor.keepId(),cursor.rev(),cursor.keepId(),cursor.rev());
    }

    // Temporary loss of team access does not destroy a personal selection. A revoked device does.
    @Override public Optional<Keep> current(Keep candidate) {
        return db.query("""
                SELECT k.id,k.userId,k.assetId,k.queryText,k.note,k.rev,k.keptAt
                FROM asset_keep k JOIN asset a ON a.id=k.assetId
                WHERE k.id=? AND k.rev=? AND k.userId=? AND k.assetId=?
                  AND a.kind='IMAGE' AND a.status<>'DELETING'
                  AND ((a.origin='CLOUD' AND a.pictureId IS NOT NULL)
                    OR (a.origin='DEVICE' AND a.ownerUserId=k.userId AND EXISTS (
                        SELECT 1 FROM asset_source s JOIN device d ON d.id=s.deviceId
                        WHERE s.id=a.sourceId AND s.userId=k.userId AND d.userId=k.userId
                          AND s.status IN ('ACTIVE','PAUSED','UNAVAILABLE') AND d.status='ACTIVE')))
                """,(rs,i) -> new Keep(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4),
                rs.getString(5),rs.getLong(6),rs.getTimestamp(7).toInstant()),
                candidate.id(),candidate.rev(),candidate.userId(),candidate.assetId()).stream().findFirst();
    }

    @Override public boolean orphan(Keep candidate) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT NOT EXISTS (SELECT 1 FROM asset WHERE id=?)
                """,Boolean.class,candidate.assetId()));
    }

    @Override public void expire(Instant before, LocalDate day) {
        db.update("DELETE FROM keep_op WHERE createTime<? LIMIT 1000",Timestamp.from(before));
        db.update("DELETE FROM keep_quota_day WHERE quotaDay<? LIMIT 1000",day);
    }
}
