package com.ses.service.notification;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 通知履歴の「通知種別」絞り込みで使う分類（#540）。
 * 画面からは {@code category:<分類>} を type として送り、通知 mapper の SQL がこのクラスの
 * {@link #likePatterns(String)} を OGNL で呼んで {@code n.type LIKE ...} の OR 条件に展開する。
 * 個別の種別（{@code CONTRACT_END} 等）を渡した場合は従来どおり完全一致で絞り込む。
 */
public final class NotificationTypeCategory {

    public static final String PREFIX = "category:";

    /** 分類 → 通知種別のパターン（末尾 {@code *} は前方一致、それ以外は完全一致）。 */
    private static final Map<String, List<String>> CATEGORIES = Map.of(
            "approval", List.of("APPROVAL_*"),
            "security", List.of("ACCOUNT_SECURITY", "BREAK_GLASS_ACTIVE", "EXTERNAL_ACCOUNT_REVOKE_ALERT",
                    "FILE_RESCAN", "PRIVACY_ADMIN_*", "PRIVACY_DSAR_*"),
            "asset", List.of("ASSET_*"),
            "acceptance", List.of("ACCEPTANCE_*"),
            "order", List.of("ORDER_*"),
            "expense", List.of("EXPENSE_*"),
            "task", List.of("TASK_*"),
            "attendance", List.of("TIMESHEET_*", "ATTENDANCE_*", "ATT_*", "LEAVE_*"));

    private NotificationTypeCategory() {
    }

    /** {@code category:<既知の分類>} のときだけ true。未知の分類は完全一致扱いになり何も一致しない。 */
    public static boolean isCategory(String type) {
        return categoryPatterns(type) != null;
    }

    /** SQL の LIKE 用パターン。{@code _} はエスケープし、前方一致は {@code %} に置き換える。 */
    public static List<String> likePatterns(String type) {
        List<String> patterns = categoryPatterns(type);
        if (patterns == null) {
            return List.of();
        }
        return patterns.stream()
                .map(p -> {
                    boolean prefix = p.endsWith("*");
                    String body = (prefix ? p.substring(0, p.length() - 1) : p).replace("_", "\\_");
                    return prefix ? body + "%" : body;
                })
                .toList();
    }

    /** 分類に属する通知種別か（テスト・画面表示用）。 */
    public static boolean matches(String category, String notificationType) {
        List<String> patterns = categoryPatterns(category);
        if (patterns == null || notificationType == null) {
            return false;
        }
        return patterns.stream().anyMatch(p -> p.endsWith("*")
                ? notificationType.startsWith(p.substring(0, p.length() - 1))
                : notificationType.equals(p));
    }

    private static List<String> categoryPatterns(String type) {
        if (type == null || !type.startsWith(PREFIX)) {
            return null;
        }
        return CATEGORIES.get(type.substring(PREFIX.length()).toLowerCase(Locale.ROOT));
    }
}
