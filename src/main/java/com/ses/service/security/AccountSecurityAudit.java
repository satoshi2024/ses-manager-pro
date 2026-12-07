package com.ses.service.security;

import com.ses.config.MyBatisPlusConfig;
import com.ses.entity.AuditLog;
import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;

import java.time.Clock;
import java.util.UUID;

/** 口座の安全の操作の監査の行（{@code ACCOUNT_*}）。 */
public final class AccountSecurityAudit {

    private static final String METHOD = "SECURITY";
    private static final String URI = "/api/users/security";

    private AccountSecurityAudit() {
    }

    /** @param targetUserId 対象の利用者（特定の利用者に結び付かない操作なら null） */
    public static AuditLog entry(String code, Long targetUserId, Long operatorId, String operatorName, String detail, Clock clock) {
        AuditLog entry = new AuditLog();
        entry.setUsername(operatorName);
        entry.setMethod(METHOD);
        entry.setUri(URI);
        entry.setStatus(200);
        entry.setApplicationCode(code);
        entry.setSuccessFlag(true);
        if (targetUserId != null) {
            entry.setReferenceType("SYS_USER");
            entry.setReferenceId(targetUserId);
        }
        entry.setActorType(operatorId == null ? ActorType.SYSTEM.name() : ActorType.HUMAN.name());
        entry.setConfirmationSource(operatorId == null ? ConfirmationSource.SCHEDULER_POLL.name()
                : ConfirmationSource.MANUAL_API.name());
        entry.setHumanUserId(operatorId);
        entry.setAfterState(detail);
        entry.setCorrelationId(UUID.randomUUID().toString());
        entry.setCreatedAt(MyBatisPlusConfig.AutoFillMetaObjectHandler.rowTimestamp(clock));
        return entry;
    }
}
