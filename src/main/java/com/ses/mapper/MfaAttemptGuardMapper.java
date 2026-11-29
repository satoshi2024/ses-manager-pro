package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.MfaAttemptGuard;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface MfaAttemptGuardMapper extends BaseMapper<MfaAttemptGuard> {

    /** lock しない照会。無い行を {@code FOR UPDATE} で探すと gap lock を取り、別の利用者の最初の試行と deadlock しうる。 */
    @Select("SELECT * FROM t_mfa_attempt_guard WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND session_key_hash = #{sessionKeyHash} AND source_hash = #{sourceHash} "
            + "AND deleted_flag = 0 LIMIT 1")
    MfaAttemptGuard selectByScope(@Param("tenantId") String tenantId,
                                  @Param("userId") Long userId,
                                  @Param("sessionKeyHash") String sessionKeyHash,
                                  @Param("sourceHash") String sourceHash);

    /** 行の lock（主キー。既にある行だけ）。 */
    @Select("SELECT * FROM t_mfa_attempt_guard WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    MfaAttemptGuard selectByIdForUpdate(@Param("id") Long id);

    /** 回数・window・止める期限を書く（消す時は null を書く。{@code updateById} は null の列を書かない）。 */
    @Update("UPDATE t_mfa_attempt_guard SET failed_count = #{failedCount}, window_started_at = #{windowStartedAt}, "
            + "locked_until = #{lockedUntil}, long_window_started_at = #{longWindowStartedAt}, "
            + "long_failed_count = #{longFailedCount}, updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND deleted_flag = 0")
    int store(@Param("id") Long id,
              @Param("failedCount") int failedCount,
              @Param("windowStartedAt") LocalDateTime windowStartedAt,
              @Param("lockedUntil") LocalDateTime lockedUntil,
              @Param("longWindowStartedAt") LocalDateTime longWindowStartedAt,
              @Param("longFailedCount") int longFailedCount);

    /** 管理者の解除。本人の全ての行（どの送信元・session の分も）の回数と止めた期限を消す。 */
    @Update("UPDATE t_mfa_attempt_guard SET failed_count = 0, window_started_at = NULL, locked_until = NULL, "
            + "long_window_started_at = NULL, long_failed_count = 0, updated_at = CURRENT_TIMESTAMP "
            + "WHERE tenant_id = #{tenantId} AND user_id = #{userId} AND deleted_flag = 0")
    int release(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    /** 本人の確認が（いずれかの送信元で）止まっている期限。止まっていなければ null。 */
    @Select("SELECT MAX(locked_until) FROM t_mfa_attempt_guard WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND locked_until > #{now} AND deleted_flag = 0")
    LocalDateTime selectLockedUntil(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                    @Param("now") LocalDateTime now);
}
