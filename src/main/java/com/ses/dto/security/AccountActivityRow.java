package com.ses.dto.security;

import java.time.LocalDateTime;

/**
 * 本人の口座の安全に関わる記録の1行（監査か {@code t_account_security_event}）。
 *
 * @param code       監査の code か、出来事の種類
 * @param occurredAt 日時
 */
public record AccountActivityRow(String code, LocalDateTime occurredAt) {
}
