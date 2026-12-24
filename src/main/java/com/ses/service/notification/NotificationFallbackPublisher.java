package com.ses.service.notification;

import com.ses.common.constant.StatusConstants;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 担当者宛の業務通知を、担当者が解決できない場合に管理者へ届ける共通経路（#1219）。
 *
 * <p>宛先ユーザーも組織も無い通知は全体配信へフォールバックさせず破棄するのが
 * {@code NotificationServiceImpl} の規約（#797）だが、担当営業が未設定の契約・要員の
 * {@code CONTRACT_END} / {@code BENCH_LONG} 等はそのままでは誰にも届かず、
 * 「通知が1件も無い」状態になっていた。呼出側がこの経路を通すことで、
 * 担当者が居ない・退職/無効化されている・別 tenant の場合は tenant 内の有効な
 * 管理者全員へ個別配信する。管理者も解決できない場合だけ、破棄せず
 * {@code SYSTEM} 通知として残す（更新ドラフト生成エラーの通知と同じ扱い。
 * menuKey は元の種別から解決されるため、閲覧はそのメニューを持つロールに限られる）。
 *
 * <p>本人宛でなければならない通知（勤怠未提出リマインド等）には使わないこと。
 * 他人へ漏らすくらいなら届かない方がよい通知は、従来どおり宛先未解決で止める。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationFallbackPublisher {

    private final SysUserMapper sysUserMapper;
    private final NotificationService notificationService;

    /** 管理者一覧のキャッシュ（tenant 単位、1時間）。日次バッチが要員ごとに引き直さないため。 */
    private static final long ADMIN_CACHE_TTL_MILLIS = 3_600_000L;
    private String cachedAdminTenantId;
    private List<Long> cachedAdminIds;
    private long cachedAdminAtMillis;

    /**
     * 担当者へ通知し、担当者が解決できなければ管理者（居なければ SYSTEM）へ通知する。
     *
     * @return 実際に発行した通知の件数（担当者宛なら1、管理者宛なら管理者数、SYSTEMなら1）
     */
    public int publishToUserOrAdmins(Long userId, String type, String title, String message,
                                     String linkUrl, String dedupeKey) {
        return publishToUserOrAdmins(userId, type, title, message, linkUrl, dedupeKey, null);
    }

    /**
     * {@link #publishToUserOrAdmins(Long, String, String, String, String, String)} の
     * menuKey 指定版。SYSTEM へ落とす場合も元の種別のメニューで閲覧範囲を絞るために使う
     * （担当者・管理者宛では種別から menuKey が解決されるため、ここでは使わない）。
     */
    public int publishToUserOrAdmins(Long userId, String type, String title, String message,
                                     String linkUrl, String dedupeKey, String menuKey) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (isActiveUser(userId, tenantId)) {
            notificationService.publishToUser(userId, type, title, message, linkUrl, dedupeKey);
            return 1;
        }
        List<Long> adminIds = activeAdminIds(tenantId);
        if (adminIds.isEmpty()) {
            log.warn("担当者も管理者も解決できないためSYSTEM通知として残します: type={} dedupeKey={}",
                    type, dedupeKey);
            notificationService.publish("SYSTEM", title, message, linkUrl, dedupeKey, menuKey);
            return 1;
        }
        for (Long adminId : adminIds) {
            notificationService.publishToUser(adminId, type, title, message, linkUrl, dedupeKey);
        }
        return adminIds.size();
    }

    /** tenant 内の有効なユーザーかどうか（未設定・無効化・論理削除・別 tenant は false）。 */
    public boolean isActiveUser(Long userId, String tenantId) {
        if (userId == null || tenantId == null) {
            return false;
        }
        SysUser user = sysUserMapper.selectByIdAndTenant(userId, tenantId);
        return user != null && Integer.valueOf(1).equals(user.getStatus());
    }

    /** tenant 内の有効な管理者ID。同一 tenant の連続呼出しでは1時間キャッシュを使う。 */
    public synchronized List<Long> activeAdminIds(String tenantId) {
        if (tenantId != null && tenantId.equals(cachedAdminTenantId) && cachedAdminIds != null
                && System.currentTimeMillis() - cachedAdminAtMillis < ADMIN_CACHE_TTL_MILLIS) {
            return cachedAdminIds;
        }
        List<SysUser> admins = sysUserMapper.selectActiveByRoleAndTenant(
                StatusConstants.ROLE_ADMIN, tenantId);
        List<Long> ids = admins == null ? List.of() : admins.stream()
                .filter(java.util.Objects::nonNull)
                .map(SysUser::getId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        cachedAdminTenantId = tenantId;
        cachedAdminIds = ids;
        cachedAdminAtMillis = System.currentTimeMillis();
        return ids;
    }
}
