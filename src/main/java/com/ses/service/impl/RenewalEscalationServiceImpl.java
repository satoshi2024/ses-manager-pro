package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.constant.StatusConstants;
import com.ses.dto.contract.ContractDraftStatusDto;
import com.ses.entity.Contract;
import com.ses.entity.SysUser;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.RenewalEscalationService;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@link RenewalEscalationService} の実装（FR-06）。
 * 段階設定（{@code m_system_config.renewal.escalation-days} 例 "30:営業,14:上長"）に従い、
 * 更新期限のN日前に到達しても未対応の契約を、担当営業→上長（管理者/マネージャー、組織階層が
 * 無いため固定）の順で通知する。
 *
 * <p>「未対応」= renewal_decision が NULL（継続確定/更新不要の明示判断なし）かつ、
 * 更新ドラフトがあっても未確定（{@code RenewalCalendarServiceImpl} と同一の判定基準）。
 * dedupe は月粒度（{@code dedupeKey} に年月を含める）で、対応済みになった契約は次回実行の
 * 抽出クエリ自体に含まれなくなるため自然に通知が止まる。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RenewalEscalationServiceImpl implements RenewalEscalationService {

    private static final String CONFIG_KEY = "renewal.escalation-days";
    private static final String DEFAULT_STAGES = "30:営業,14:上長";
    /** 終了日超過からこの日数を過ぎた契約はエスカレーションを打ち切る（0以下で無期限）。 */
    private static final String CONFIG_KEY_MAX_OVERDUE = "renewal.escalation-max-overdue-days";
    private static final int DEFAULT_MAX_OVERDUE_DAYS = 90;
    private static final String ROLE_SALES = "営業";
    private static final String ROLE_SUPERIOR = "上長";

    private final ContractMapper contractMapper;
    private final SysUserMapper sysUserMapper;
    private final SystemConfigService systemConfigService;
    private final NotificationService notificationService;

    @Override
    public int escalateUnhandled() {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<Stage> stages = parseStages(systemConfigService.getString(CONFIG_KEY, DEFAULT_STAGES));
        if (stages.isEmpty()) {
            return 0;
        }

        List<Contract> candidates = contractMapper.selectListForTenant(new LambdaQueryWrapper<Contract>()
                .eq(Contract::getStatus, StatusConstants.CONTRACT_ACTIVE)
                .isNotNull(Contract::getEndDate)
                .isNull(Contract::getRenewalDecision), tenantId);
        if (candidates.isEmpty()) {
            return 0;
        }

        Set<Long> confirmedOriginalIds = resolveConfirmedOriginalIds(candidates);
        LocalDate today = LocalDate.now();
        // 終了日を大きく過ぎたまま「稼動中」で放置された契約は、更新交渉としては既に手遅れであり、
        // 何もしなければ毎月エスカレーションが飛び続けて通知が実質ノイズ化する。
        // 打ち切り日数を過ぎたものは対象外にする（0以下で無効化＝従来どおり無期限）。
        int maxOverdueDays = systemConfigService.getInt(CONFIG_KEY_MAX_OVERDUE, DEFAULT_MAX_OVERDUE_DAYS);
        LocalDate oldestEndDate = maxOverdueDays > 0 ? today.minusDays(maxOverdueDays) : null;
        String monthKey = YearMonth.now().toString();
        // 上長(管理者/マネージャー)は組織階層が無く契約に依らず固定なので、対象契約×ステージの数だけ
        // 都度問い合わせず実行1回につき1度だけ解決する。
        List<SysUser> superiors = null;
        int notified = 0;

        for (Contract c : candidates) {
            if (confirmedOriginalIds.contains(c.getId())) {
                continue; // 対応済み(更新ドラフト確定)はエスカレーション対象外
            }
            if (oldestEndDate != null && c.getEndDate().isBefore(oldestEndDate)) {
                continue; // 終了日を大幅に超過。恒久的な通知ループを避けるため打ち切る
            }
            for (Stage stage : stages) {
                LocalDate escalationDate = c.getEndDate().minusDays(stage.days());
                if (today.isBefore(escalationDate)) {
                    continue;
                }
                if (superiors == null && (ROLE_SUPERIOR.equals(stage.role())
                        || (ROLE_SALES.equals(stage.role()) && !isActiveSalesUser(c, tenantId)))) {
                    superiors = resolveSuperiors(tenantId);
                }
                notified += notifyStage(c, stage, monthKey, superiors, tenantId);
            }
        }
        return notified;
    }

    private List<SysUser> resolveSuperiors(String tenantId) {
        List<SysUser> superiors = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId)
                .in(SysUser::getRole, StatusConstants.ROLE_ADMIN, StatusConstants.ROLE_MANAGER)
                .eq(SysUser::getStatus, 1));
        return superiors == null ? List.of() : superiors;
    }

    /** 担当営業が tenant 内の有効ユーザーかどうか（未帰属・無効化・別 tenant は false）。 */
    private boolean isActiveSalesUser(Contract c, String tenantId) {
        if (c.getSalesUserId() == null) {
            return false;
        }
        SysUser user = sysUserMapper.selectByIdAndTenant(c.getSalesUserId(), tenantId);
        return user != null && Integer.valueOf(1).equals(user.getStatus());
    }

    private int notifyStage(Contract c, Stage stage, String monthKey, List<SysUser> superiors,
                            String tenantId) {
        String dedupeKey = "RENEWAL_ESCALATION:" + c.getId() + ":" + stage.days() + ":" + monthKey;
        String message = "[\"notification.msg.RENEWAL_ESCALATION\", \"" + emptyToDash(c.getContractNo()) + "\", \""
                + stage.days() + "\", \"" + c.getEndDate() + "\"]";
        String title = "契約更新エスカレーション";

        if (ROLE_SALES.equals(stage.role())) {
            if (isActiveSalesUser(c, tenantId)) {
                notificationService.publishToUser(c.getSalesUserId(), "RENEWAL_ESCALATION", title, message,
                        NotificationLinks.contractRenewal(c.getId()), dedupeKey);
                return 1;
            }
            // 未帰属・無効な担当営業の契約は上長(管理者/マネージャー)へ届ける。
            // 宛先なしの publish は破棄され誰にも届かなかった(#1219。CONTRACT_END等と同じ規約)。
            List<SysUser> recipients = superiors == null ? resolveSuperiors(tenantId) : superiors;
            for (SysUser u : recipients) {
                notificationService.publishToUser(u.getId(), "RENEWAL_ESCALATION", title, message,
                        NotificationLinks.contractRenewal(c.getId()), dedupeKey);
            }
            return recipients.size();
        }
        if (ROLE_SUPERIOR.equals(stage.role())) {
            for (SysUser u : superiors) {
                notificationService.publishToUser(u.getId(), "RENEWAL_ESCALATION", title, message,
                        NotificationLinks.contractRenewal(c.getId()), dedupeKey);
            }
            return superiors.size();
        }
        log.warn("renewal.escalation-days に未知の通知先ロールが指定されています: {}", stage.role());
        return 0;
    }

    /** 更新ドラフトが確定済み(稼動中/終了)である元契約IDの集合。 */
    private Set<Long> resolveConfirmedOriginalIds(List<Contract> candidates) {
        List<Long> ids = candidates.stream().map(Contract::getId).collect(Collectors.toList());
        List<ContractDraftStatusDto> drafts = contractMapper.selectDraftStatusesByOriginalIds(ids,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        Map<Long, Boolean> confirmedByOriginalId = new HashMap<>();
        for (ContractDraftStatusDto d : drafts) {
            // 解約(=更新が取り消された)は確定扱いにしない。ここで対応済みと誤判定すると、
            // 実際には後続契約が無いままエスカレーションが恒久的に止まってしまう。
            boolean confirmed = StatusConstants.CONTRACT_ACTIVE.equals(d.getStatus())
                    || StatusConstants.CONTRACT_ENDED.equals(d.getStatus());
            confirmedByOriginalId.merge(d.getRenewedFromContractId(), confirmed, (a, b) -> a || b);
        }
        return confirmedByOriginalId.entrySet().stream()
                .filter(Map.Entry::getValue)
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    private String emptyToDash(String v) {
        return (v == null || v.isEmpty()) ? "-" : v;
    }

    private List<Stage> parseStages(String config) {
        List<Stage> stages = new ArrayList<>();
        if (config == null || config.isBlank()) {
            return stages;
        }
        for (String part : config.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            String[] kv = trimmed.split(":", 2);
            if (kv.length != 2) continue;
            try {
                int days = Integer.parseInt(kv[0].trim());
                String role = kv[1].trim();
                if (!role.isEmpty()) {
                    stages.add(new Stage(days, role));
                }
            } catch (NumberFormatException e) {
                log.warn("renewal.escalation-days の段階設定が不正です: {}", trimmed);
            }
        }
        return stages;
    }

    private record Stage(int days, String role) {
    }
}
