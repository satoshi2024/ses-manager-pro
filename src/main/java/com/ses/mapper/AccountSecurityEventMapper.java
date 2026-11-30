package com.ses.mapper;

import com.ses.dto.security.AccountActivityRow;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 口座の安全の記録（{@code t_account_security_event}。V212）。追記と、保存期間を過ぎた行の削除だけ（更新の文を持たない）。 */
@Mapper
public interface AccountSecurityEventMapper {

    @Insert("INSERT INTO t_account_security_event (tenant_id, user_id, event_type, operator_user_id, reason, bootstrap, "
            + "occurred_at) VALUES (#{tenantId}, #{userId}, #{eventType}, #{operatorUserId}, #{reason}, #{bootstrap}, #{occurredAt})")
    int insert(@Param("tenantId") String tenantId, @Param("userId") Long userId, @Param("eventType") String eventType,
               @Param("operatorUserId") Long operatorUserId, @Param("reason") String reason,
               @Param("bootstrap") int bootstrap, @Param("occurredAt") LocalDateTime occurredAt);

    /** 本人以外が、指定の時刻の後に変えた件数（bootstrap の間の操作を除く）。 */
    @Select("<script>SELECT COUNT(*) FROM t_account_security_event WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND occurred_at &gt; #{since} AND bootstrap = 0 AND (operator_user_id IS NULL OR operator_user_id &lt;&gt; #{userId}) "
            + "AND event_type IN <foreach collection='types' item='type' open='(' separator=',' close=')'>#{type}</foreach></script>")
    int countChangesByOthers(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                             @Param("since") LocalDateTime since, @Param("types") Collection<String> types);

    /** 指定の種類の最後の日時（無ければ null）。 */
    @Select("SELECT MAX(occurred_at) FROM t_account_security_event WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND event_type = #{eventType}")
    LocalDateTime selectLatestAt(@Param("tenantId") String tenantId, @Param("userId") Long userId, @Param("eventType") String eventType);

    /** 本人の口座を管理者が変えた最近の出来事（新しい順）。 */
    @Select("SELECT event_type AS code, occurred_at FROM t_account_security_event WHERE tenant_id = #{tenantId} "
            + "AND user_id = #{userId} AND occurred_at >= #{since} ORDER BY id DESC LIMIT #{limit}")
    List<AccountActivityRow> selectRecent(@Param("tenantId") String tenantId, @Param("userId") Long userId,
                                          @Param("since") LocalDateTime since, @Param("limit") int limit);

    /** 保存期間を過ぎた行を消す（{@code limit} 件まで。同じ内容は監査に残る）。 */
    @Delete("DELETE FROM t_account_security_event WHERE id IN (SELECT id FROM (SELECT id FROM t_account_security_event "
            + "WHERE occurred_at < #{before} ORDER BY occurred_at LIMIT #{limit}) old)")
    int purge(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
