package com.ses.service.security;

import java.util.Arrays;
import java.util.List;

/** 利用者の口座が変えられた出来事（{@code t_account_security_event.event_type}）。 */
public enum AccountSecurityEventType {
    ACTIVATION_ISSUED(true), ACTIVATION_REVOKED(false),
    /** 設定コードで本人の資格情報が設定された（操作者は発行した管理者。発行から使用までの時間で冷却を過ぎさせない）。 */
    ACTIVATION_COMPLETED(true),
    MFA_RESET(true),
    /** 停止の解除。停止は、他人が誤りを続けるだけで起こせるため、冷却にしない（ENT-AUTH-E2 P2-10）。 */
    LOGIN_STOP_RELEASED(false),
    ROLE_CHANGED(true), PERMISSION_GROUP_CHANGED(true), ENABLED(true), PASSWORD_SET(true),
    /** 外部 ID（OIDC）の登記。登記した人は、その ID で本人として入れる（ENT-AUTH-E2 P1-1）。 */
    EXTERNAL_IDENTITY_LINKED(true),
    /** 外部 ID（OIDC）の登録の解除。入れる手段を減らすだけなので、冷却にしない（ENT-AUTH-F2）。 */
    EXTERNAL_IDENTITY_REVOKED(false),
    /** 利用者名の変更（名前で引く「最近のログイン」の始まりにする）。 */
    USERNAME_CHANGED(false);

    private final boolean cooling;

    AccountSecurityEventType(boolean cooling) {
        this.cooling = cooling;
    }

    /** 変えられた管理者が、24時間は二人の確認に加われない出来事か。 */
    public boolean isCooling() {
        return cooling;
    }

    public static List<String> coolingTypes() {
        return Arrays.stream(values()).filter(type -> type.cooling).map(Enum::name).toList();
    }
}
