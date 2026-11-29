package com.ses.service.security;

import java.util.Arrays;
import java.util.List;

/** 管理者が利用者の口座を変えた出来事（{@code t_account_security_event.event_type}）。 */
public enum AccountSecurityEventType {
    ACTIVATION_ISSUED(true), ACTIVATION_REVOKED(false), MFA_RESET(true), LOGIN_STOP_RELEASED(true), ROLE_CHANGED(true),
    PERMISSION_GROUP_CHANGED(true), ENABLED(true), PASSWORD_SET(true);

    private final boolean cooling;

    AccountSecurityEventType(boolean cooling) {
        this.cooling = cooling;
    }

    /** 変えられた管理者が、24時間は二人の確認の2人目になれない出来事。 */
    public static List<String> coolingTypes() {
        return Arrays.stream(values()).filter(type -> type.cooling).map(Enum::name).toList();
    }
}
