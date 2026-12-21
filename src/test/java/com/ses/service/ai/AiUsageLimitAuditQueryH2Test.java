package com.ses.service.ai;

import com.ses.entity.AuditLog;
import com.ses.mapper.AuditLogMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #724 AI-06 利用上限の集計クエリ（review中2）。実H2でSQLを実行し、
 * 当該tenantのRESULT行と当該利用者のATTEMPT行だけが返ることを固定する。
 * mockではSQL自体が検証できないため、mapperを直接呼ぶ。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AiUsageLimitAuditQueryH2Test {

    @Autowired
    private AuditLogMapper auditLogMapper;

    private static final LocalDateTime AT = LocalDateTime.of(2026, 3, 15, 10, 0);

    private AuditLog row(String code, String tenant, Long userId, String username, String decision) {
        AuditLog row = new AuditLog();
        row.setApplicationCode(code);
        row.setMethod("AI_SEND");
        row.setActorType("HUMAN");
        row.setConfirmationSource("MANUAL_API");
        row.setStatus(200);
        row.setSuccessFlag(true);
        row.setUri("ai-external-send://host/CHAT?provider=gemini&tenant=" + tenant + "&le=7");
        row.setBeforeState("decision=" + decision + ";digest=-;purpose=CHAT;model=m");
        row.setAfterState("outcome=RESPONSE_RECEIVED;totTok=100");
        row.setHumanUserId(userId);
        row.setUsername(username);
        row.setIdempotencyKey("attempt-" + code + "-" + tenant + "-" + userId);
        row.setCreatedAt(AT);
        auditLogMapper.insert(row);
        return row;
    }

    @Test
    void tenantと利用者で絞り他tenant他利用者とCopilot行を返さない() {
        row(AiExternalSendAuditor.APPLICATION_RESULT, "tenanta", 1L, "user", "ordinary-external-send");
        row(AiExternalSendAuditor.APPLICATION_RESULT, "tenant-b", 1L, "user", "ordinary-external-send");
        row(AiExternalSendAuditor.APPLICATION_ATTEMPT, "tenant-b", 1L, "user", "ordinary-external-send");
        row(AiExternalSendAuditor.APPLICATION_ATTEMPT, "tenanta", 2L, "other", "ordinary-external-send");
        row(AiExternalSendAuditor.APPLICATION_RESULT, "tenanta", 1L, "user", "decision-123");

        List<AuditLog> rows = auditLogMapper.selectOrdinaryAiExternalSendForLimits(
                AT.toLocalDate().atStartOfDay(), "&tenant=tenanta&",
                AT.toLocalDate().atStartOfDay(), 1L, "user");
        // RESULT(tenanta) 1件 + ATTEMPT(user1、tenant不問) 1件
        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(AuditLog::getApplicationCode)
                .containsExactlyInAnyOrder(AiExternalSendAuditor.APPLICATION_RESULT,
                        AiExternalSendAuditor.APPLICATION_ATTEMPT);
        // #869 予約との重複排除に使うattemptId（idempotency_key）も返す
        assertThat(rows).extracting(AuditLog::getIdempotencyKey)
                .containsExactlyInAnyOrder(
                        "attempt-AI_EXTERNAL_SEND_RESULT-tenanta-1",
                        "attempt-AI_EXTERNAL_SEND_ATTEMPT-tenant-b-1");

        // tenant枝だけ（利用者上限なし）
        assertThat(auditLogMapper.selectOrdinaryAiExternalSendForLimits(
                AT.toLocalDate().atStartOfDay(), "&tenant=tenanta&", null, 1L, "user"))
                .hasSize(1);
        // 利用者枝だけ（tenant上限なし）
        assertThat(auditLogMapper.selectOrdinaryAiExternalSendForLimits(
                null, null, AT.toLocalDate().atStartOfDay(), 1L, "user"))
                .hasSize(1);
    }
}
