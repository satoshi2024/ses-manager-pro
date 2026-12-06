package com.ses.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/** ログイン等の節流（{@code t_login_throttle}。V212）。行は鍵付きの hash だけを持つ。 */
@Mapper
public interface LoginThrottleMapper {

    /** 節流の1行。 */
    record Row(Long id, LocalDateTime windowStartedAt, Integer attemptCount, LocalDateTime blockedUntil) {
    }

    @Select("SELECT id, window_started_at AS windowStartedAt, attempt_count AS attemptCount, blocked_until AS blockedUntil "
            + "FROM t_login_throttle WHERE tenant_id = #{tenantId} AND kind = #{kind} AND account_hash = #{accountHash} "
            + "AND source_hash = #{sourceHash}")
    Row select(@Param("tenantId") String tenantId, @Param("kind") String kind, @Param("accountHash") String accountHash,
               @Param("sourceHash") String sourceHash);

    @Select("SELECT id, window_started_at AS windowStartedAt, attempt_count AS attemptCount, blocked_until AS blockedUntil "
            + "FROM t_login_throttle WHERE id = #{id} FOR UPDATE")
    Row selectForUpdate(@Param("id") Long id);

    @Insert("INSERT INTO t_login_throttle (tenant_id, kind, account_hash, source_hash, attempt_count, touched_at) "
            + "VALUES (#{tenantId}, #{kind}, #{accountHash}, #{sourceHash}, 0, #{now})")
    int insert(@Param("tenantId") String tenantId, @Param("kind") String kind, @Param("accountHash") String accountHash,
               @Param("sourceHash") String sourceHash, @Param("now") LocalDateTime now);

    @Update("UPDATE t_login_throttle SET window_started_at = #{windowStartedAt}, attempt_count = #{attemptCount}, "
            + "blocked_until = #{blockedUntil}, touched_at = #{now} WHERE id = #{id}")
    int store(@Param("id") Long id, @Param("windowStartedAt") LocalDateTime windowStartedAt,
              @Param("attemptCount") int attemptCount, @Param("blockedUntil") LocalDateTime blockedUntil,
              @Param("now") LocalDateTime now);

    /** 停止の間に断った最初の1回か（上限ちょうどの行にだけ印を付ける。並んだ拒否のうち1つだけが 1 を返す）。 */
    @Update("UPDATE t_login_throttle SET attempt_count = attempt_count + 1 WHERE id = #{id} AND attempt_count = #{limit} "
            + "AND blocked_until IS NOT NULL")
    int markRefused(@Param("id") Long id, @Param("limit") int limit);

    /** 指定の口座の全ての行の回数と期限を消す（管理者の解除）。 */
    @Update("UPDATE t_login_throttle SET window_started_at = NULL, attempt_count = 0, blocked_until = NULL "
            + "WHERE tenant_id = #{tenantId} AND account_hash = #{accountHash}")
    int releaseAccount(@Param("tenantId") String tenantId, @Param("accountHash") String accountHash);

    /** 使われなくなった行を消す（鍵付きの hash と回数だけの行。受け付けない期限も過ぎている）。 */
    @Delete("DELETE FROM t_login_throttle WHERE id IN (SELECT id FROM (SELECT id FROM t_login_throttle WHERE touched_at < #{before} "
            + "AND (blocked_until IS NULL OR blocked_until < #{before}) ORDER BY touched_at LIMIT #{limit}) old)")
    int purge(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
