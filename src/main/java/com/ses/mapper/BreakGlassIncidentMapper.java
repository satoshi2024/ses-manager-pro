package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.BreakGlassIncident;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

@Mapper
public interface BreakGlassIncidentMapper extends BaseMapper<BreakGlassIncident> {

    /**
     * 有効な incident: 起票者と別の管理者が承認したもの（起票1＋承認1。ENT-AUTH-F1 裁定5。{@code approved_by_2} は使わない）か、配備の設定に
     * よる緊急の入口のもの（key が {@code EMERGENCY:}。{@code EmergencyAccessMode}）。
     */
    @Select("SELECT * FROM t_break_glass_incident WHERE tenant_id = #{tenantId} "
            + "AND status = 'ACTIVE' AND idp_outage_confirmed = 1 "
            + "AND ((approved_by_1 IS NOT NULL AND approved_by_1 <> requested_by) OR incident_key LIKE 'EMERGENCY:%') "
            + "AND enabled_from <= #{now} AND enabled_until > #{now} "
            + "AND deleted_flag = 0 ORDER BY enabled_from DESC LIMIT 1")
    BreakGlassIncident selectActive(@Param("tenantId") String tenantId, @Param("now") LocalDateTime now);

    @Select("SELECT * FROM t_break_glass_incident WHERE tenant_id = #{tenantId} AND incident_key = #{incidentKey} "
            + "AND deleted_flag = 0")
    BreakGlassIncident selectByKey(@Param("tenantId") String tenantId, @Param("incidentKey") String incidentKey);

    /** 開いたままの配備の設定による緊急の入口の incident（期限を過ぎた行も含む。ENT-AUTH-F1b P2-2）。 */
    @Select("SELECT * FROM t_break_glass_incident WHERE tenant_id = #{tenantId} AND status = 'ACTIVE' "
            + "AND incident_key LIKE 'EMERGENCY:%' AND deleted_flag = 0 ORDER BY id")
    java.util.List<BreakGlassIncident> selectActiveEmergency(@Param("tenantId") String tenantId);

    /** 緊急の入口の incident を閉じる（ACTIVE の行だけ。並んだ起動の片方だけが閉じる）。 */
    @org.apache.ibatis.annotations.Update("UPDATE t_break_glass_incident SET status = 'CLOSED', closed_at = #{now} "
            + "WHERE tenant_id = #{tenantId} AND id = #{id} AND status = 'ACTIVE' AND incident_key LIKE 'EMERGENCY:%' AND deleted_flag = 0")
    int closeEmergency(@Param("tenantId") String tenantId, @Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 緊急の口座の登録し直しの、承認の期限の内の承認待ちの申請（key の接頭辞 {@code ACCOUNT_RESET:<対象の id>:}）。呼出元は対象の利用者行を
     * lock してから呼ぶ（同じ口座の申請が並んでも、後の申請は先の commit の後の行を読む）。
     */
    @Select("SELECT * FROM t_break_glass_incident WHERE tenant_id = #{tenantId} AND status = 'PENDING' "
            + "AND incident_key LIKE CONCAT(REPLACE(#{keyPrefix}, '_', '!_'), '%') ESCAPE '!' "
            + "AND enabled_until > #{now} AND deleted_flag = 0 "
            + "ORDER BY id LIMIT 1 FOR UPDATE")
    BreakGlassIncident selectOpenAccountResetForUpdate(@Param("tenantId") String tenantId, @Param("keyPrefix") String keyPrefix,
                                                       @Param("now") LocalDateTime now);

    @Select("SELECT * FROM t_break_glass_incident WHERE id = #{id} AND tenant_id = #{tenantId} "
            + "AND deleted_flag = 0")
    BreakGlassIncident selectByIdAndTenant(@Param("tenantId") String tenantId, @Param("id") Long id);

    @Select("SELECT * FROM t_break_glass_incident WHERE id = #{id} AND tenant_id = #{tenantId} "
            + "AND deleted_flag = 0 FOR UPDATE")
    BreakGlassIncident selectByIdForUpdate(@Param("tenantId") String tenantId, @Param("id") Long id);
}
