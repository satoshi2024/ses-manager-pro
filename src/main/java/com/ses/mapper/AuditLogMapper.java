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
     * 通常用途（#657）の外部送信監査のうち、利用上限の集計に必要な行だけ（#724 AI-06）。
     * 集計は新規テーブルを作らずこの監査行から数えるが、全tenantの当月行は読まない:
     * tenant上限用は {@code resultSince} 以降で uri のtenant断片（{@code &tenant=<正規化値>&}）が
     * 一致するRESULT行だけ、利用者回数用は {@code attemptSince} 以降で当該利用者のATTEMPT行だけを返す。
     * どちらか不要な上限は対応する引数をnullにしてその枝を落とす。
     * before_state先頭の固定値で通常用途だけに絞る（経営Copilotは決定IDが入り、別ledgerで数える）。
     * 返すのは集計に必要な列だけであり、prompt・応答は監査自体に含まれない。
     * {@code idempotency_key}（attemptId）は送信中予約との重複排除に使う（#869）。
     * 最終判定（token換算・利用者一致）は呼出側がJava側で行うため、ここでは候補を広めに返してよい。
     */
    @Select("<script>SELECT application_code, uri, before_state, after_state, human_user_id, username, created_at, idempotency_key "
            + "FROM t_audit_log "
            + "WHERE before_state LIKE 'decision=ordinary-external-send;%' AND ("
            + "<if test='tenantFragment != null'>"
            + "(application_code = 'AI_EXTERNAL_SEND_RESULT' AND created_at &gt;= #{resultSince} "
            + "AND POSITION(#{tenantFragment} IN uri) &gt; 0)"
            + "</if>"
            + "<if test='tenantFragment != null and attemptSince != null'> OR </if>"
            + "<if test='attemptSince != null'>"
            + "(application_code = 'AI_EXTERNAL_SEND_ATTEMPT' AND created_at &gt;= #{attemptSince} "
            + "AND (human_user_id = #{userId} OR username = #{username}))"
            + "</if>"
            + ")</script>")
    List<AuditLog> selectOrdinaryAiExternalSendForLimits(@Param("resultSince") LocalDateTime resultSince,
                                                         @Param("tenantFragment") String tenantFragment,
                                                         @Param("attemptSince") LocalDateTime attemptSince,
                                                         @Param("userId") Long userId,
                                                         @Param("username") String username);
}
