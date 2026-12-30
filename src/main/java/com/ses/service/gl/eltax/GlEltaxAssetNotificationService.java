package com.ses.service.gl.eltax;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.util.MessageUtils;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.gl.GlFixedAssetMapper;
import com.ses.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 償却資産申告の12月通知（AC-16 #1580、段7）。
 *
 * <p>毎年12月に、翌年1月1日時点で申告対象の資産が1つでもあるテナントの、
 * 会計帳簿の権限を持つ人（管理者・マネージャー。段1で general-ledger メニューを付与した役割）へ、
 * 申告期限（翌年1月31日）付きで通知する。対象が無ければ通知しない。
 * 同じ年への再実行は通知の dedupe キーで1回に抑える（冪等）。</p>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class GlEltaxAssetNotificationService {

    static final String TYPE = "GL_ELTAX_ASSET_FILING";
    private static final List<String> ACCOUNTING_ROLES = List.of("管理者", "マネージャー");

    private final GlFixedAssetMapper fixedAssetMapper;
    private final SysUserMapper sysUserMapper;
    private final NotificationService notificationService;

    /**
     * 指定した年の12月分として通知する（テスト・手動確認から明示的に起動できる）。
     *
     * @return 通知した人数（対象資産が無い、または宛先が無いときは0）
     */
    public int notifyForTenant(String tenantId, int decemberYear) {
        LocalDate asOf = LocalDate.of(decemberYear + 1, 1, 1);
        List<GlFixedAsset> assets = fixedAssetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId));
        List<GlFixedAsset> reportable = assets == null ? List.of()
                : assets.stream().filter(a -> GlDepreciableAssetEligibility.isReportable(a, asOf)).toList();
        if (reportable.isEmpty()) {
            return 0;
        }
        Set<Long> entityIds = new TreeSet<>();
        reportable.forEach(a -> {
            if (a.getLegalEntityId() != null) {
                entityIds.add(a.getLegalEntityId());
            }
        });
        List<SysUser> recipients = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId)
                .in(SysUser::getRole, ACCOUNTING_ROLES)
                .eq(SysUser::getStatus, 1));
        if (recipients == null || recipients.isEmpty()) {
            log.warn("償却資産申告の通知先（管理者・マネージャー）がいません: tenant={} year={}",
                    tenantId, decemberYear);
            return 0;
        }
        LocalDate deadline = LocalDate.of(decemberYear + 1, 1, 31);
        String title = MessageUtils.getMessage("gl.eltax.notification.title", String.valueOf(asOf.getYear()));
        String message = MessageUtils.getMessage("gl.eltax.notification.message",
                asOf, reportable.size(), entityIds.size(), deadline);
        String dedupeKey = "GL_ELTAX_ASSET:" + tenantId + ":" + decemberYear;
        for (SysUser recipient : recipients) {
            notificationService.publishToUser(recipient.getId(), TYPE, title, message,
                    NotificationLinks.GENERAL_LEDGER_ELTAX, dedupeKey, "general-ledger");
        }
        return recipients.size();
    }
}
