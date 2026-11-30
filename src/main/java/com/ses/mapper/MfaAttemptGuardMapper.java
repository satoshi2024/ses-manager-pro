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
            + "locked_until = #{lockedUntil}, updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND deleted_flag = 0")
    int store(@Param("id") Long id,
              @Param("failedCount") int failedCount,
              @Param("windowStartedAt") LocalDateTime windowStartedAt,
              @Param("lockedUntil") LocalDateTime lockedUntil);
}
