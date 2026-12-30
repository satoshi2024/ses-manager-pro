package com.ses.service.gl.eltax;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.gl.GlFixedAssetMapper;
import com.ses.service.NotificationService;
import com.ses.service.notification.NotificationMessageText;
import com.ses.service.security.AuthorizationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 償却資産申告の12月通知（AC-16 #1580、段7）。
 *
 * <p>毎年12月に、翌年1月1日時点で申告対象の資産が1つでもあれば、
 * 会計帳簿の権限（{@code general-ledger.view}）を持つ管理者・マネージャーへ、
 * 申告期限（翌年1月31日。土日なら翌営業日）付きで通知する。
 * 件数は受信者の法人スコープ内だけを数える（管理者は tenant 内全法人、
 * マネージャーは所属組織の法人だけ。{@code GlScopeService} と同じ境界）。
 * 所属の基準日は送信当日（12月1日固定にすると、月中に入った所属が漏れる）。
 * 題名・本文は生成時の言語で解決せず key 形式で保存し、表示時に訳す。
 * スコープ内に対象が無い人・権限の無い人には通知しない。
 * 同じ年への再実行は通知の dedupe キーで1回に抑える（冪等）。
 * 機能スイッチOFFの間は何もしない（scheduler 側でも判定する二重化）。</p>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class GlEltaxAssetNotificationService {

    static final String TYPE = "GL_ELTAX_ASSET_FILING";
    private static final List<String> ACCOUNTING_ROLES = List.of("管理者", "マネージャー");

    private final GeneralLedgerProperties properties;
    private final GlFixedAssetMapper fixedAssetMapper;
    private final SysUserMapper sysUserMapper;
    private final AttendanceScopeMapper attendanceScopeMapper;
    private final AuthorizationService authorizationService;
    private final NotificationService notificationService;
    private final Clock clock;

    /**
     * 指定した年の12月分として通知する（テスト・手動確認から明示的に起動できる）。
     *
     * @return 通知した人数（対象資産が無い、または宛先が無いときは0）
     */
    public int notifyForTenant(String tenantId, int decemberYear) {
        if (!properties.isEnabled()) {
            return 0;
        }
        LocalDate asOf = LocalDate.of(decemberYear + 1, 1, 1);
        List<GlFixedAsset> assets = fixedAssetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId));
        List<GlFixedAsset> reportable = assets == null ? List.of()
                : assets.stream().filter(a -> GlDepreciableAssetEligibility.isReportable(a, asOf)).toList();
        if (reportable.isEmpty()) {
            return 0;
        }
        List<SysUser> candidates = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId)
                .in(SysUser::getRole, ACCOUNTING_ROLES)
                .eq(SysUser::getStatus, 1));
        if (candidates == null || candidates.isEmpty()) {
            log.warn("償却資産申告の通知先（管理者・マネージャー）がいません: tenant={} year={}",
                    tenantId, decemberYear);
            return 0;
        }
        LocalDate deadline = filingDeadline(decemberYear + 1);
        String title = NotificationMessageText.keyForm(
                "gl.eltax.notification.title", String.valueOf(asOf.getYear()));
        String dedupeKey = "GL_ELTAX_ASSET:" + tenantId + ":" + decemberYear;
        LocalDate scopeAsOf = LocalDate.now(clock);
        int sent = 0;
        for (SysUser recipient : candidates) {
            try {
                // 管理者は AuthorizationService の短絡許可と同じ扱い。それ以外は
                // group の deny・割当まで含めた実際の action 判定で確かめる
                // （役割名だけで送ると、権限を外されたマネージャーへ件数が漏れる）。
                if (!"管理者".equals(recipient.getRole())
                        && !authorizationService.isAllowedForActor(tenantId, recipient.getId(),
                                recipient.getRole(), "general-ledger.view")) {
                    continue;
                }
                List<GlFixedAsset> scoped = scopedAssets(recipient, reportable, scopeAsOf);
                if (scoped.isEmpty()) {
                    continue;
                }
                Set<Long> entityIds = new TreeSet<>();
                scoped.forEach(a -> {
                    if (a.getLegalEntityId() != null) {
                        entityIds.add(a.getLegalEntityId());
                    }
                });
                String message = NotificationMessageText.keyForm("gl.eltax.notification.message",
                        asOf, scoped.size(), entityIds.size(), deadline);
                notificationService.publishToUser(recipient.getId(), TYPE, title, message,
                        NotificationLinks.GENERAL_LEDGER_ELTAX, dedupeKey, "general-ledger");
                sent++;
            } catch (Exception e) {
                // 権限判定・スコープ取得・送信のどれで失敗しても、1人の失敗で
                // 残りの宛先を止めない（次回実行は dedupe で送信済みの人に
                // 重ねず、この人だけへ再送できる）。
                log.error("償却資産申告の12月通知に失敗しました: tenant={} year={} userId={}",
                        tenantId, decemberYear, recipient.getId(), e);
            }
        }
        if (sent == 0) {
            log.warn("償却資産申告の通知先（権限と法人スコープを満たす人）がいません: tenant={} year={}",
                    tenantId, decemberYear);
        }
        return sent;
    }

    /** 受信者の法人スコープ内の対象資産。管理者は全法人、マネージャーは所属組織の法人だけ。 */
    private List<GlFixedAsset> scopedAssets(SysUser recipient, List<GlFixedAsset> reportable,
                                            LocalDate scopeAsOf) {
        if ("管理者".equals(recipient.getRole())) {
            return reportable;
        }
        List<Long> allowed = attendanceScopeMapper.selectLegalEntityIdsByUser(recipient.getId(), scopeAsOf);
        if (allowed == null || allowed.isEmpty()) {
            return List.of();
        }
        Set<Long> allowedIds = new HashSet<>(allowed);
        return reportable.stream()
                .filter(a -> a.getLegalEntityId() != null && allowedIds.contains(a.getLegalEntityId()))
                .toList();
    }

    /** 申告期限（1月31日。土曜・日曜なら翌営業日へ繰り延べる。#1580: 2027年は2月1日）。 */
    static LocalDate filingDeadline(int reportYear) {
        LocalDate deadline = LocalDate.of(reportYear, 1, 31);
        while (deadline.getDayOfWeek() == DayOfWeek.SATURDAY
                || deadline.getDayOfWeek() == DayOfWeek.SUNDAY) {
            deadline = deadline.plusDays(1);
        }
        return deadline;
    }
}
