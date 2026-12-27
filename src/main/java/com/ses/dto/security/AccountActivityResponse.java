package com.ses.dto.security;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 本人の最近のログイン・失敗・停止（本人だけに返す）。
 *
 * @param pendingLogins 第二要素の前のlogin（パスワードだけが済んだ）の今の件数
 * @param events        最近の出来事（新しい順）
 */
public record AccountActivityResponse(int pendingLogins, List<Event> events) {

    /** 出来事の種類（画面の文言と1対1。templates/security/settings.html）。 */
    public enum Kind {
        SIGNED_IN, SIGNED_IN_REMEMBERED_DEVICE, DEVICE_REMEMBERED, PASSWORD_CONFIRMED, FAILED, STOPPED, CONFIRMATION_CODE_FAILED, RECOVERY_CODE_FAILED, RECOVERY_CODE_USED, RECOVERY_CODES_REISSUED, AUTHENTICATOR_REGISTERED,
        ACTIVATED, RELEASED_BY_ADMINISTRATOR, CHANGED_BY_ADMINISTRATOR
    }

    public record Event(Kind kind, LocalDateTime at) {
    }
}
