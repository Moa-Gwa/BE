package com.moagwa.portal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** {@code portal_connections} 테이블 기반 {@link PortalConnectionStore} 구현체. 모든 쿼리는 사용자 id로 한정 */
@Repository
@RequiredArgsConstructor
public class JdbcPortalConnectionStore implements PortalConnectionStore {

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    public Optional<PortalConnection> find(long userId) {
        return jdbc.query("""
                SELECT user_id, encrypted_portal_id, encrypted_portal_pw, status, last_grade_hash,
                       last_grades_json, last_checked_at, created_at
                  FROM portal_connections WHERE user_id = :u""",
                new MapSqlParameterSource("u", userId), JdbcPortalConnectionStore::map)
                .stream().findFirst();
    }

    @Override
    public void save(long userId, String encryptedPortalId, String encryptedPortalPw, Instant now) {
        jdbc.update("""
                INSERT INTO portal_connections
                    (user_id, encrypted_portal_id, encrypted_portal_pw, status, last_checked_at, created_at, updated_at)
                VALUES (:u, :id, :pw, 'ACTIVE', :now, :now, :now)
                ON CONFLICT (user_id) DO UPDATE
                   SET encrypted_portal_id = :id, encrypted_portal_pw = :pw, status = 'ACTIVE',
                       last_grade_hash = NULL, last_grades_json = NULL, last_checked_at = :now, updated_at = :now""",
                new MapSqlParameterSource().addValue("u", userId).addValue("id", encryptedPortalId)
                        .addValue("pw", encryptedPortalPw).addValue("now", Timestamp.from(now)));
    }

    @Override
    public void delete(long userId) {
        jdbc.update("DELETE FROM portal_connections WHERE user_id = :u", new MapSqlParameterSource("u", userId));
    }

    @Override
    public void markAuthFailed(long userId, Instant now) {
        jdbc.update("""
                UPDATE portal_connections SET status = 'AUTH_FAILED', last_checked_at = :now, updated_at = :now
                 WHERE user_id = :u""",
                new MapSqlParameterSource().addValue("u", userId).addValue("now", Timestamp.from(now)));
    }

    @Override
    public void touchChecked(long userId, Instant now) {
        jdbc.update("UPDATE portal_connections SET last_checked_at = :now, updated_at = :now WHERE user_id = :u",
                new MapSqlParameterSource().addValue("u", userId).addValue("now", Timestamp.from(now)));
    }

    @Override
    public void updateGrades(long userId, String fingerprint, String gradesJson, Instant now) {
        jdbc.update("""
                UPDATE portal_connections
                   SET last_grade_hash = :hash, last_grades_json = :json, last_checked_at = :now, updated_at = :now
                 WHERE user_id = :u""",
                new MapSqlParameterSource().addValue("u", userId).addValue("hash", fingerprint)
                        .addValue("json", gradesJson).addValue("now", Timestamp.from(now)));
    }

    @Override
    public List<PortalConnection> active(int limit) {
        return jdbc.query("""
                SELECT user_id, encrypted_portal_id, encrypted_portal_pw, status, last_grade_hash,
                       last_grades_json, last_checked_at, created_at
                  FROM portal_connections
                 WHERE status = 'ACTIVE'
                 ORDER BY last_checked_at NULLS FIRST, user_id
                 LIMIT :limit""", new MapSqlParameterSource(Map.of("limit", limit)),
                JdbcPortalConnectionStore::map);
    }

    private static PortalConnection map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new PortalConnection(rs.getLong("user_id"), rs.getString("encrypted_portal_id"),
                rs.getString("encrypted_portal_pw"), rs.getString("status"), rs.getString("last_grade_hash"),
                rs.getString("last_grades_json"), instant(rs.getTimestamp("last_checked_at")),
                instant(rs.getTimestamp("created_at")));
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
