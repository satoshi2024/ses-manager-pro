package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.UserSession;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface UserSessionMapper extends BaseMapper<UserSession> {

    @Select("SELECT * FROM t_user_session WHERE tenant_id = #{tenantId} "
            + "AND session_id_hash = #{sessionIdHash} AND deleted_flag = 0 LIMIT 1")
    UserSession selectBySessionHash(@Param("tenantId") String tenantId,
                                    @Param("sessionIdHash") String sessionIdHash);

    @Select("SELECT * FROM t_user_session WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND revoked_at IS NULL AND idle_expires_at > #{now} AND expires_at > #{now} "
            + "AND second_factor_pending = 0 AND deleted_flag = 0 ORDER BY issued_at DESC")
    List<UserSession> selectActiveByUser(@Param("tenantId") String tenantId,
                                         @Param("userId") Long userId,
                                         @Param("now") LocalDateTime now);

    @Update("UPDATE t_user_session SET last_seen_at = #{now}, idle_expires_at = #{idleExpiresAt}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND revoked_at IS NULL "
            + "AND idle_expires_at > #{now} AND expires_at > #{now} AND deleted_flag = 0")
    int touch(@Param("id") Long id,
              @Param("now") LocalDateTime now,
              @Param("idleExpiresAt") LocalDateTime idleExpiresAt);

    /**
     * backup の書込み静止の間に使い続けた session の、解除の後の最初の touch（RB-QUIESCE U-14）。idle の期限は呼出し側が
     * 「静止中の最終利用 + idle の長さ」で確かめた後なので、行の {@code idle_expires_at} では絞らない（失効・最長の有効期間は絞る）。
     */
    @Update("UPDATE t_user_session SET last_seen_at = #{now}, idle_expires_at = #{idleExpiresAt}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND revoked_at IS NULL "
            + "AND expires_at > #{now} AND deleted_flag = 0")
    int touchCarriedOver(@Param("id") Long id,
                         @Param("now") LocalDateTime now,
                         @Param("idleExpiresAt") LocalDateTime idleExpiresAt);

    /**
     * 第一要素だけで登録した行を、第二要素まで済んだ行にする（ENT-AUTH-D A4）。失効・期限切れ・別の利用者・既に済んだ行は 0 行。
     */
    @Update("UPDATE t_user_session SET second_factor_pending = 0, issued_at = #{now}, last_seen_at = #{now}, "
            + "idle_expires_at = #{idleExpiresAt}, expires_at = #{expiresAt}, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND user_id = #{userId} AND second_factor_pending = 1 AND revoked_at IS NULL "
            + "AND idle_expires_at > #{now} AND expires_at > #{now} AND deleted_flag = 0")
    int completeSecondFactor(@Param("id") Long id,
                             @Param("userId") Long userId,
                             @Param("now") LocalDateTime now,
                             @Param("idleExpiresAt") LocalDateTime idleExpiresAt,
                             @Param("expiresAt") LocalDateTime expiresAt);

    @Update("UPDATE t_user_session SET revoked_at = #{now}, revoke_reason = #{reason}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND revoked_at IS NULL AND deleted_flag = 0")
    int revoke(@Param("id") Long id,
               @Param("now") LocalDateTime now,
               @Param("reason") String reason);

    @Update("UPDATE t_user_session SET revoked_at = #{now}, revoke_reason = #{reason}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND revoked_at IS NULL AND deleted_flag = 0")
    int revokeAllForUser(@Param("tenantId") String tenantId,
                         @Param("userId") Long userId,
                         @Param("now") LocalDateTime now,
                         @Param("reason") String reason);

    @Update("UPDATE t_user_session SET revoked_at = #{now}, revoke_reason = #{reason}, "
            + "updated_at = CURRENT_TIMESTAMP WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND session_id_hash <> #{currentHash} AND revoked_at IS NULL AND deleted_flag = 0")
    int revokeOthers(@Param("tenantId") String tenantId,
                     @Param("userId") Long userId,
                     @Param("currentHash") String currentHash,
                     @Param("now") LocalDateTime now,
                     @Param("reason") String reason);

    /** 有効な「第二要素の前」の行（古い順）。 */
    @Select("SELECT * FROM t_user_session WHERE tenant_id = #{tenantId} AND user_id = #{userId} AND second_factor_pending = 1 "
            + "AND revoked_at IS NULL AND expires_at > #{now} AND deleted_flag = 0 ORDER BY id")
    List<UserSession> selectPendingByUser(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                          @Param("now") LocalDateTime now);

    /** 期限を過ぎた「第二要素の前」の行を失効にする（件数に残さない）。 */
    @Update("UPDATE t_user_session SET revoked_at = #{now}, revoke_reason = 'SECOND_FACTOR_EXPIRED', updated_at = CURRENT_TIMESTAMP "
            + "WHERE tenant_id = #{tenantId} AND user_id = #{userId} AND second_factor_pending = 1 AND revoked_at IS NULL "
            + "AND expires_at <= #{now} AND deleted_flag = 0")
    int expirePending(@Param("tenantId") String tenantId, @Param("userId") Long userId, @Param("now") LocalDateTime now);
}
