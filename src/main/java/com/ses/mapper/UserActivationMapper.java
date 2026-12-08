package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.UserActivation;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 設定コード（{@code t_user_activation}。V212）。発行・使用・取消しは、利用者行の lock の下で行う。 */
@Mapper
public interface UserActivationMapper extends BaseMapper<UserActivation> {

    @Select("SELECT * FROM t_user_activation WHERE tenant_id = #{tenantId} AND code_hash = #{codeHash} AND deleted_flag = 0")
    UserActivation selectByCodeHash(@Param("tenantId") String tenantId, @Param("codeHash") String codeHash);

    /**
     * 緊急の口座の登録し直しの承認で出したコードの行（緊急の手続の一覧に今の状態を出すため。ENT-BREAKGLASS-UI の独立 review（6f7cab34）
     * P3-3）。申請の行は発行の行の id を持たないため、対象・発行した管理者・発行の時刻（承認の時刻の前後の窓。DATETIME の丸めを含む）で引く。
     * コードの hash は読まない。
     */
    @Select("SELECT id, user_id, purpose, active_purpose, issued_by, issued_at, expires_at, closed_at, closed_reason "
            + "FROM t_user_activation WHERE tenant_id = #{tenantId} AND user_id = #{userId} AND purpose = 'BREAK_GLASS_RESET' "
            + "AND issued_by = #{issuedBy} AND issued_at BETWEEN #{issuedFrom} AND #{issuedTo} AND deleted_flag = 0 ORDER BY id")
    List<UserActivation> selectBreakGlassResetIssued(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                                     @Param("issuedBy") Long issuedBy,
                                                     @Param("issuedFrom") LocalDateTime issuedFrom,
                                                     @Param("issuedTo") LocalDateTime issuedTo);

    @Select("SELECT * FROM t_user_activation WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    UserActivation selectByIdForUpdate(@Param("id") Long id);

    @Select("SELECT * FROM t_user_activation WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND active_purpose IS NOT NULL AND deleted_flag = 0 ORDER BY id")
    List<UserActivation> selectActive(@Param("tenantId") String tenantId, @Param("userId") Long userId);

    @Select("SELECT * FROM t_user_activation WHERE tenant_id = #{tenantId} AND active_purpose IS NOT NULL "
            + "AND expires_at <= #{now} AND deleted_flag = 0 ORDER BY id LIMIT #{limit}")
    List<UserActivation> selectExpired(@Param("tenantId") String tenantId, @Param("now") LocalDateTime now,
                                       @Param("limit") int limit);

    /** 有効なコードを終える（有効でなければ 0 行）。設定の途中の secret も消す。 */
    @Update("UPDATE t_user_activation SET active_purpose = NULL, closed_at = #{closedAt}, closed_reason = #{reason}, "
            + "closed_by = #{closedBy}, pending_totp_secret = NULL, pending_key_version = NULL, pending_created_at = NULL, "
            + "updated_at = CURRENT_TIMESTAMP WHERE id = #{id} AND active_purpose IS NOT NULL AND deleted_flag = 0")
    int close(@Param("id") Long id, @Param("reason") String reason, @Param("closedBy") Long closedBy,
              @Param("closedAt") LocalDateTime closedAt);

    @Update("UPDATE t_user_activation SET pending_totp_secret = #{secret}, pending_key_version = #{keyVersion}, "
            + "pending_created_at = #{createdAt}, updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND active_purpose IS NOT NULL AND deleted_flag = 0")
    int savePending(@Param("id") Long id, @Param("secret") String secret, @Param("keyVersion") String keyVersion,
                    @Param("createdAt") LocalDateTime createdAt);

    /** 終わってから保存期間を過ぎた行を消す（{@code limit} 件まで。有効なコードの行は消さない）。 */
    @Delete("DELETE FROM t_user_activation WHERE id IN (SELECT id FROM (SELECT id FROM t_user_activation "
            + "WHERE closed_at < #{before} AND active_purpose IS NULL ORDER BY closed_at LIMIT #{limit}) old)")
    int purge(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
