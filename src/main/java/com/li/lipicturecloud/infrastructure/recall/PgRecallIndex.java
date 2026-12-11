package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.*;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

public class PgRecallIndex implements RecallIndex {
    private final JdbcTemplate jdbc;

    public PgRecallIndex(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String UPSERT = """
            INSERT INTO recall_segment_index(segment_id,asset_id,origin,owner_user_id,space_id,captured_at,terms,desc_vec,text_vec)
            VALUES (?,?,?,?,?,?,?,CAST(? AS vector),CAST(? AS vector))
            ON CONFLICT (segment_id) DO UPDATE SET asset_id=EXCLUDED.asset_id, origin=EXCLUDED.origin,
                owner_user_id=EXCLUDED.owner_user_id, space_id=EXCLUDED.space_id, captured_at=EXCLUDED.captured_at,
                terms=EXCLUDED.terms, desc_vec=EXCLUDED.desc_vec, text_vec=EXCLUDED.text_vec, updated_at=now()
            """;

    @Override
    public void upsert(List<IndexedSegment> segments) {
        if (segments.isEmpty()) return;
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (PreparedStatement ps = connection.prepareStatement(UPSERT)) {
                for (IndexedSegment s : segments) {
                    ps.setLong(1, s.segmentId());
                    ps.setLong(2, s.assetId());
                    ps.setString(3, s.origin().name());
                    ps.setObject(4, s.ownerUserId());
                    ps.setObject(5, s.spaceId());
                    ps.setTimestamp(6, Timestamp.from(s.capturedAt()));
                    ps.setArray(7, connection.createArrayOf("text", s.terms().toArray(String[]::new)));
                    ps.setString(8, PgVectorLiteral.of(s.descVector()));
                    ps.setString(9, PgVectorLiteral.of(s.textVector()));
                    ps.addBatch();
                }
                ps.executeBatch();
                return null;
            }
        });
    }

    @Override
    public void removeByAsset(long assetId) {
        jdbc.update("DELETE FROM recall_segment_index WHERE asset_id = ?", assetId);
    }

    @Override
    public void removeSegments(Collection<Long> ids) {
        if (ids.isEmpty()) return;
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (PreparedStatement ps = connection.prepareStatement("DELETE FROM recall_segment_index WHERE segment_id = ANY(?)")) {
                ps.setArray(1, connection.createArrayOf("bigint", ids.toArray(Long[]::new)));
                ps.executeUpdate();
                return null;
            }
        });
    }

    private static final String SCORED = """
            WITH q AS (SELECT CAST(? AS vector) AS v, CAST(? AS text[]) AS t),
            scored AS (
                SELECT s.segment_id, s.asset_id,
                       1 - (s.desc_vec <=> q.v) AS d,
                       1 - (s.text_vec <=> q.v) AS x,
                       cardinality(ARRAY(SELECT unnest(s.terms) INTERSECT SELECT unnest(q.t)))::float8
                           / greatest(cardinality(q.t), 1) AS l
                FROM recall_segment_index s, q
                WHERE (s.origin = 'DEVICE' AND s.owner_user_id = ?)
                   OR (s.origin = 'CLOUD' AND s.space_id = ANY(?))
            )
            """;
    private static final String SEARCH = SCORED + """
            , ranked AS (
                SELECT segment_id, asset_id, d, x, l, 0.45 * d + 0.30 * x + 0.25 * l AS score,
                       row_number() OVER (PARTITION BY asset_id ORDER BY 0.45 * d + 0.30 * x + 0.25 * l DESC, segment_id) AS rn
                FROM scored
            )
            SELECT segment_id, asset_id, d, x, l FROM ranked
            WHERE rn <= ?
            ORDER BY score DESC, segment_id
            LIMIT ?
            """;

    @Override
    public List<RecallHit> search(RecallScope scope, float[] queryVector, Set<String> queryTerms, int limit) {
        return jdbc.execute((ConnectionCallback<List<RecallHit>>) connection -> {
            try (PreparedStatement ps = connection.prepareStatement(SEARCH)) {
                ps.setString(1, PgVectorLiteral.of(queryVector));
                ps.setArray(2, connection.createArrayOf("text", queryTerms.toArray(String[]::new)));
                ps.setLong(3, scope.userId());
                ps.setArray(4, connection.createArrayOf("bigint", scope.spaceIds().toArray(Long[]::new)));
                ps.setInt(5, SEGMENTS_PER_ASSET);
                ps.setInt(6, Math.clamp(limit, 0, MAX_SEGMENTS));
                return readHits(ps);
            }
        });
    }
    private static List<RecallHit> readHits(PreparedStatement ps) throws java.sql.SQLException {
        List<RecallHit> hits = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                double d = rs.getDouble(3), x = rs.getDouble(4), l = rs.getDouble(5);
                hits.add(new RecallHit(rs.getLong(1), rs.getLong(2), RecallScoring.score(d, x, l), d, x, l));
            }
        }
        return hits;
    }

    @Override
    public List<RecallHit> documentPageScores(RecallScope scope, float[] vector, Set<String> terms, Set<Long> documentAssets) {
        if (documentAssets.isEmpty()) return List.of();
        String sql = SCORED + """
                SELECT segment_id, asset_id, d, x, l FROM scored WHERE asset_id = ANY(?)
                ORDER BY 0.45*d + 0.30*x + 0.25*l DESC, segment_id
                """;
        return jdbc.execute((ConnectionCallback<List<RecallHit>>) connection -> {
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, PgVectorLiteral.of(vector));
                ps.setArray(2, connection.createArrayOf("text", terms.toArray(String[]::new)));
                ps.setLong(3, scope.userId());
                ps.setArray(4, connection.createArrayOf("bigint", scope.spaceIds().toArray(Long[]::new)));
                ps.setArray(5, connection.createArrayOf("bigint", documentAssets.toArray(Long[]::new)));
                return readHits(ps);
            }
        });
    }
}
