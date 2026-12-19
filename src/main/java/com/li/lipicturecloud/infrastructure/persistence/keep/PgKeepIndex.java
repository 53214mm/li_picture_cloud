package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.application.keep.KeepIndex;
import com.li.lipicturecloud.domain.keep.KeepRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.SqlArrayValue;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.*;

public class PgKeepIndex implements KeepIndex {
    private final JdbcTemplate jdbc;
    private final JdbcTemplate queries;
    private static final RowMapper<KeepRow> ROW = (rs, n) -> new KeepRow(rs.getLong(1), rs.getLong(2));

    public PgKeepIndex(DataSource pool) {
        jdbc = new JdbcTemplate(pool);
        jdbc.setQueryTimeout(5);
        queries = new JdbcTemplate(pool);
        queries.setQueryTimeout(2);
    }

    @Override
    public int add(long keepId, long rev, long userId, Set<String> terms, float[] vec) {
        return jdbc.update("""
                INSERT INTO recall_keep_index(keep_id,rev,user_id,terms,vec)
                VALUES (?,?,?,?,CAST(? AS vector)) ON CONFLICT (keep_id,rev) DO NOTHING
                """, keepId, rev, userId, new SqlArrayValue("text", terms.toArray()), Arrays.toString(vec));
    }

    @Override
    public int remove(long keepId, long rev) {
        return jdbc.update("DELETE FROM recall_keep_index WHERE keep_id=? AND rev=?", keepId, rev);
    }

    private static final String SCORE = """
            WITH q AS (SELECT CAST(? AS vector) AS v, CAST(? AS text[]) AS t),
            scored AS (
                SELECT i.keep_id, i.rev,
                       0.75 * (1 - (i.vec <=> q.v)) +
                       0.25 * cardinality(ARRAY(SELECT unnest(i.terms) INTERSECT SELECT unnest(q.t)))::float8
                            / greatest(cardinality(q.t), 1) AS score
                FROM recall_keep_index i, q WHERE i.user_id = ?
            )
            SELECT keep_id, rev, score FROM scored WHERE score >= ? AND score < 'Infinity'::float8
            """;

    @Override
    public List<Hit> search(long userId, float[] vec, Set<String> terms, double minScore, int limit, Hit after) {
        if (limit <= 0) return List.of();
        // Negating the score converts the mixed direction order to an ascending tuple comparison.
        String cursor = after == null ? "" : " AND (-score,keep_id,rev) > (?,?,?)";
        var args = new ArrayList<Object>();
        Collections.addAll(args, Arrays.toString(vec), new SqlArrayValue("text", terms.toArray()), userId, minScore);
        if (after != null) Collections.addAll(args, -after.score(), after.keepId(), after.rev());
        args.add(limit);
        return queries.query(SCORE + cursor + " ORDER BY score DESC,keep_id,rev LIMIT ?",
                (rs,n) -> new Hit(rs.getLong(1),rs.getLong(2),rs.getDouble(3)), args.toArray());
    }

    @Override
    public List<KeepRow> pageOlderThan(KeepRow after, int limit, Duration age) {
        if (limit <= 0) return List.of();
        String sql = "SELECT keep_id,rev FROM recall_keep_index WHERE created_at < now() - ? * interval '1 millisecond'";
        String order = " ORDER BY keep_id,rev LIMIT ?";
        if (after == null) return jdbc.query(sql + order, ROW, age.toMillis(), limit);
        return jdbc.query(sql + " AND (keep_id,rev) > (?,?)" + order, ROW, age.toMillis(), after.keepId(), after.rev(), limit);
    }

    @Override
    public Set<KeepRow> existing(Collection<KeepRow> rows) {
        if (rows.isEmpty()) return Set.of();
        return Set.copyOf(jdbc.query("""
                SELECT keep_id,rev FROM recall_keep_index
                JOIN unnest(?::bigint[], ?::bigint[]) AS wanted(keep_id,rev) USING (keep_id,rev)
                """, ROW, new SqlArrayValue("bigint", rows.stream().map(KeepRow::keepId).toArray()),
                new SqlArrayValue("bigint", rows.stream().map(KeepRow::rev).toArray())));
    }
}
