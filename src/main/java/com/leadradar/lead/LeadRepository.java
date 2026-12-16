package com.leadradar.lead;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class LeadRepository {
    private final JdbcClient jdbc;
    private final Clock clock;

    public LeadRepository(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 标记帖子已处理；第一次见到返回 true，重复返回 false。 */
    public boolean markSeen(String dedupKey) {
        try {
            jdbc.sql("INSERT INTO seen_posts (dedup_key, seen_at) VALUES (:k, :t)")
                    .param("k", dedupKey)
                    .param("t", Timestamp.from(clock.instant()))
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    public long save(Lead lead) {
        var now = Timestamp.from(clock.instant());
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                        INSERT INTO leads (merchant_id, source, post_url, post_text, summary_zh, reply_vi, score,
                                           status, created_at, updated_at)
                        VALUES (:m, :s, :u, :t, :sum, :r, :score, :st, :now, :now)
                        """)
                .param("m", lead.merchant().id())
                .param("s", lead.post().source())
                .param("u", lead.post().url())
                .param("t", lead.post().text())
                .param("sum", lead.summaryZh())
                .param("r", lead.suggestedReply())
                .param("score", lead.score())
                .param("st", LeadStatus.NEW.name())
                .param("now", now)
                .update(keys, "id");
        return keys.getKey().longValue();
    }

    public Optional<StoredLead> findById(long id) {
        return jdbc.sql("SELECT * FROM leads WHERE id = :id").param("id", id).query(LeadRepository::map).optional();
    }

    public List<StoredLead> find(String merchantId, LeadStatus status, int limit) {
        var sql = new StringBuilder("SELECT * FROM leads WHERE 1=1");
        var params = new java.util.HashMap<String, Object>();
        if (merchantId != null) {
            sql.append(" AND merchant_id = :m");
            params.put("m", merchantId);
        }
        if (status != null) {
            sql.append(" AND status = :st");
            params.put("st", status.name());
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");
        params.put("limit", limit);
        return jdbc.sql(sql.toString()).params(params).query(LeadRepository::map).list();
    }

    public boolean updateStatus(long id, LeadStatus status, String note) {
        // won_at 只在"非 WON → WON"时写入；重复提交 WON（如补备注）保持原成交时间；离开 WON 时清空
        return jdbc.sql("""
                        UPDATE leads SET
                            won_at = CASE WHEN :st <> 'WON' THEN NULL
                                          WHEN status = 'WON' THEN won_at
                                          ELSE :now END,
                            status = :st, note = COALESCE(:note, note), updated_at = :now
                        WHERE id = :id""")
                .param("st", status.name())
                .param("note", note)
                .param("now", Timestamp.from(clock.instant()))
                .param("id", id)
                .update() == 1;
    }

    /** 某商家在 [from, to) 时间段内新增线索数。 */
    public int countCreated(String merchantId, Instant from, Instant to) {
        return jdbc.sql("SELECT COUNT(*) FROM leads WHERE merchant_id = :m AND created_at >= :f AND created_at < :t")
                .param("m", merchantId).param("f", Timestamp.from(from)).param("t", Timestamp.from(to))
                .query(Integer.class).single();
    }

    /** 某商家在 [from, to) 时间段内成交（状态变为 WON）且目前仍为 WON 的线索数。 */
    public int countWon(String merchantId, Instant from, Instant to) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM leads
                        WHERE merchant_id = :m AND status = 'WON' AND won_at >= :f AND won_at < :t""")
                .param("m", merchantId).param("f", Timestamp.from(from)).param("t", Timestamp.from(to))
                .query(Integer.class).single();
    }

    public int countByStatus(String merchantId, LeadStatus status) {
        return jdbc.sql("SELECT COUNT(*) FROM leads WHERE merchant_id = :m AND status = :st")
                .param("m", merchantId).param("st", status.name())
                .query(Integer.class).single();
    }

    private static StoredLead map(ResultSet rs, int n) throws SQLException {
        return new StoredLead(
                rs.getLong("id"),
                rs.getString("merchant_id"),
                rs.getString("source"),
                rs.getString("post_url"),
                rs.getString("post_text"),
                rs.getString("summary_zh"),
                rs.getString("reply_vi"),
                rs.getInt("score"),
                LeadStatus.valueOf(rs.getString("status")),
                rs.getString("note"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
