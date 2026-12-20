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

    /**
     * 通常用途（#657）の外部送信監査のうち {@code since} 以降の送信前・結果行（#724 AI-06）。
     * 利用上限（tenant日/月token・利用者回数）の集計は新規テーブルを作らずこの監査行から数える。
     * before_state先頭の固定値で通常用途だけに絞る（経営Copilotは決定IDが入り、別ledgerで数える）。
     * 返すのは集計に必要な列だけであり、prompt・応答は監査自体に含まれない。
     */
    @Select("SELECT application_code, uri, before_state, after_state, human_user_id, username, created_at "
            + "FROM t_audit_log "
            + "WHERE application_code IN ('AI_EXTERNAL_SEND_ATTEMPT', 'AI_EXTERNAL_SEND_RESULT') "
            + "AND before_state LIKE 'decision=ordinary-external-send;%' "
            + "AND created_at >= #{since}")
    List<AuditLog> selectOrdinaryAiExternalSendSince(@Param("since") LocalDateTime since);
}
