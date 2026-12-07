package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.dto.security.AccountActivityRow;
import com.ses.entity.AuditLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * API操作監査ログマッパー。
 */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLog> {

    /** 本人の口座の安全に関わる最近の監査（{@code codes} だけ。新しい順）。 */
    @Select("<script>SELECT application_code AS code, created_at AS occurred_at FROM t_audit_log "
            + "WHERE username = #{username} AND created_at &gt;= #{since} "
            + "AND application_code IN <foreach collection='codes' item='code' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY id DESC LIMIT #{limit}</script>")
    List<AccountActivityRow> selectAccountActivity(@Param("username") String username, @Param("since") LocalDateTime since,
                                                   @Param("codes") Collection<String> codes, @Param("limit") int limit);
}
