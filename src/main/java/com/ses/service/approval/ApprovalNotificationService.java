package com.ses.service.approval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/** 承認設定不足など、申請transactionがrollbackしても残す通知を扱う。 */
@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class ApprovalNotificationService {

    private final SysUserMapper sysUserMapper;
    private final NotificationService notificationService;

    /**
     * route未設定通知は呼出元の申請transactionから分離する。
     * 呼出元が設定不足例外でrollbackしても管理者通知はcommitされる。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void notifyConfigGap(ApprovalRequestCommand command) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<Long> adminIds = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getTenantId, tenantId)
                        .eq(SysUser::getRole, "管理者")
                        .eq(SysUser::getStatus, 1))
                .stream().map(SysUser::getId).toList();
        if (adminIds.isEmpty()) {
            // #853同型: 宛先未指定で静かに破棄しない（tenantに有効な管理者がいない設定異常）。
            log.warn("[承認設定] route未設定通知の宛先管理者がtenant内にいません: requestType={} organizationId={}",
                    command.requestType(), command.organizationId());
        }
        String dedupeKey = "approval-config-gap-" + command.requestType() + "-" + command.organizationId();
        for (Long adminId : adminIds) {
            // #1230: 題名・本文ともkey形式で保存し、閲覧者の言語で解決する（申請種別はコードのまま）。
            notificationService.publishToUser(adminId, "APPROVAL_CONFIG_GAP",
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.title.APPROVAL_CONFIG_GAP"),
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.APPROVAL_CONFIG_GAP", command.requestType()),
                    NotificationLinks.APPROVAL_ROUTES, dedupeKey, "approval");
        }
    }

    /**
     * 申請種別コードの業務表示名（#319）。adapterが扱う全種別を網羅する。
     * 未知の種別は設定作業に必要なためコードを併記して落とさない。
     */
    private static final Map<String, String> REQUEST_TYPE_LABELS = Map.ofEntries(
            Map.entry("quotation.submit", "見積の提出"),
            Map.entry("quotation.accept", "見積の受注"),
            Map.entry("quotation.status", "見積のステータス変更"),
            Map.entry("order.cancel", "注文の取消"),
            Map.entry("order.conditionDiff", "注文の条件差異"),
            Map.entry("contract.activate", "契約の稼動開始"),
            Map.entry("contract.revisePrice", "契約の単価改定"),
            Map.entry("contract.status", "契約のステータス変更"),
            Map.entry("invoice.send", "請求書の送付"),
            Map.entry("invoice.void", "請求書の取消"),
            Map.entry("invoice.status", "請求書のステータス変更"),
            Map.entry("closing.confirm", "月次締めの確定"),
            Map.entry("closing.reopen", "月次締めの解除"),
            Map.entry("acceptance.cancel", "検収の取消"),
            Map.entry("bp_payment.confirm", "BP支払の確定"),
            Map.entry("bp_bank_account.change", "BP口座情報の変更"),
            Map.entry("expense.request", "経費申請"),
            Map.entry("leave.request", "休暇申請"),
            Map.entry("leave.cancel", "休暇申請の取消"),
            Map.entry("attendance.reopen", "勤怠締めの解除"),
            Map.entry("staffing.overallocation", "要員配置の過剰割当"),
            Map.entry("profile.change", "要員プロフィールの変更"),
            Map.entry("skill.change", "要員スキルの変更"),
            Map.entry("career.change", "要員職務経歴の変更"),
            Map.entry("LIFECYCLE_EXCEPTION", "ライフサイクル例外"),
            Map.entry("lifecycle.exception", "ライフサイクル例外"),
            Map.entry("lifecycle.waive", "ライフサイクル要件の免除"));

    public static String requestTypeLabel(String requestType) {
        if (requestType == null || requestType.isBlank()) {
            return "申請種別不明";
        }
        return REQUEST_TYPE_LABELS.getOrDefault(requestType, "申請種別（コード: " + requestType + "）");
    }
}
