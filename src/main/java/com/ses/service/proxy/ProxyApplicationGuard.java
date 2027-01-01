package com.ses.service.proxy;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.service.attendance.AttendanceScopeResolver;
import com.ses.service.attendance.AttendanceScopeSnapshot;

import java.time.LocalDate;
import java.util.Set;

/**
 * 代行申請（#1757）の共通統制。勤怠・休暇・経費で同じ判定を使う。
 *
 * <ul>
 *   <li>代行できるのは管理者・HRだけ（マネージャー・営業・要員は不可）。</li>
 *   <li>対象者の範囲は既存の法人scopeに従う。管理者は全件、HRは担当法人内の要員だけ。
 *       範囲外・所属不明は存在を漏らさず404（fail-closed）。</li>
 * </ul>
 *
 * 自己承認禁止は承認engine（代行者を承認候補から除外）と勤怠承認側で担保する。
 */
public final class ProxyApplicationGuard {

    private ProxyApplicationGuard() {
    }

    /** 代行者ロール（管理者・HR）でなければ403。代行者本人（操作者）のuser idを返す。 */
    public static Long requireProxyOperator() {
        String role = SecurityUtils.currentRole();
        if (!Set.of("管理者", "HR").contains(role)) {
            throw BusinessException.of(403, "error.proxy.roleDenied");
        }
        Long operatorId = SecurityUtils.currentUserId();
        if (operatorId == null) {
            throw BusinessException.of(403, "error.proxy.roleDenied");
        }
        return operatorId;
    }

    /**
     * 対象要員が代行者の範囲内かを確認する。管理者は全件（対象の存在確認は各serviceの
     * snapshot解決等に委ねる）。HRは対象日の所属法人が担当法人に入る場合だけ許可し、
     * それ以外は404にする。
     */
    public static void assertTargetInScope(AttendanceScopeResolver scopeResolver,
                                           Long engineerId, LocalDate asOf) {
        if (engineerId == null) {
            throw BusinessException.of(400, "error.proxy.engineerRequired");
        }
        if ("管理者".equals(SecurityUtils.currentRole())) {
            return;
        }
        // HR。resolver未配線のsliceでは範囲を証明できないためfail-closedにする。
        if (scopeResolver == null || asOf == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Set<Long> allowed = scopeResolver.allowedHrLegalEntityIds(
                SecurityUtils.currentUserId(), asOf);
        AttendanceScopeSnapshot snapshot = scopeResolver.resolveSnapshot(engineerId, null, asOf);
        if (snapshot == null || allowed == null || !allowed.contains(snapshot.legalEntityId())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }
}
