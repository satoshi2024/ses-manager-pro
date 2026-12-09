package com.ses.service.security;

import org.springframework.util.StringUtils;

/**
 * 緊急の手続（{@code t_break_glass_incident}）の行の種類。種類は {@code incident_key} の接頭辞で決める（列を足さない）。
 *
 * <ul>
 *   <li>{@link #NORMAL}: 起票1名と別の管理者1名の承認で、緊急の口座の login を許す手続（key は UUID）。</li>
 *   <li>{@link #EMERGENCY}: 配備の設定による緊急の入口（key は {@code EMERGENCY:<ticket>}。{@code EmergencyAccessMode}）。</li>
 *   <li>{@link #ACCOUNT_RESET}: 緊急の口座の登録し直しの申請（key は {@code ACCOUNT_RESET:<対象の利用者の id>:<乱数>}）。
 *       承認すると設定コードを1つ出して閉じる。login を許す行にはならない（{@code ACTIVE} にせず、{@code idp_outage_confirmed = 0}、
 *       許可する操作も空）。</li>
 * </ul>
 */
public enum BreakGlassIncidentKind {
    NORMAL, EMERGENCY, ACCOUNT_RESET;

    public static final String EMERGENCY_PREFIX = "EMERGENCY:";
    public static final String ACCOUNT_RESET_PREFIX = "ACCOUNT_RESET:";

    public static BreakGlassIncidentKind of(String incidentKey) {
        if (incidentKey != null && incidentKey.startsWith(EMERGENCY_PREFIX)) {
            return EMERGENCY;
        }
        if (incidentKey != null && incidentKey.startsWith(ACCOUNT_RESET_PREFIX)) {
            return ACCOUNT_RESET;
        }
        return NORMAL;
    }

    /** 登録し直しの申請の key（{@code incident_key} の 64 文字に収まる: 接頭辞14 + id 最大19 + 区切り1 + 乱数24）。 */
    public static String accountResetKey(Long targetUserId) {
        return ACCOUNT_RESET_PREFIX + targetUserId + ":"
                + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    }

    /** 登録し直しの申請の対象の利用者の id（申請の key でなければ null）。 */
    public static Long accountResetTarget(String incidentKey) {
        if (of(incidentKey) != ACCOUNT_RESET) {
            return null;
        }
        String rest = incidentKey.substring(ACCOUNT_RESET_PREFIX.length());
        int separator = rest.indexOf(':');
        String id = separator > 0 ? rest.substring(0, separator) : null;
        if (!StringUtils.hasText(id) || !id.chars().allMatch(Character::isDigit) || id.length() > 19) {
            return null;
        }
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
