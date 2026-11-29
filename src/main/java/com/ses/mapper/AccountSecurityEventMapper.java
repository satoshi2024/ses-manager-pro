package com.ses.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Collection;

/** 口座の安全の記録（{@code t_account_security_event}。V207）。追記だけ（更新・削除の文を持たない）。 */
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
}
