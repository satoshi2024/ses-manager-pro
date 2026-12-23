package com.ses.service.compliance;

import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;

/**
 * 均等・均衡待遇（#1026）の権限の共通判定。
 * 協定台帳・派遣先情報・説明記録・明示書の生成は管理者とHRだけ。
 * マネージャーには方式と協定の期限だけ、営業には協定対象か否かだけを
 * 見せる（{@link ComplianceFieldMask} の考え方）。本人の明示書は本人だけ。
 * 画面で隠すだけにせず、serviceでも必ず確かめる。
 */
public final class TreatmentAccess {

    private TreatmentAccess() {
    }

    public static boolean isAdminOrHr() {
        String role = SecurityUtils.currentRole();
        return StatusConstants.ROLE_ADMIN.equals(role) || StatusConstants.ROLE_HR.equals(role);
    }

    public static void assertAdminOrHr() {
        if (!isAdminOrHr()) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    /** 今の年度（4月始まり）。一般賃金の年度の注意判定に使う。 */
    public static int currentFiscalYear(java.time.LocalDate today) {
        return today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1;
    }
}
