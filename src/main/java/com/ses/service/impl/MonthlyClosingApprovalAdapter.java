package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalAction;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.MonthlyClosingService;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/** 月次締め/reopenを承認engineへ接続するadapter。金額なしrouteを使用する。 */
@Component
public class MonthlyClosingApprovalAdapter implements ApprovalTargetAdapter {

    private final MonthlyClosingService service;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final ApprovalActionMapper approvalActionMapper;
    private final SysUserMapper sysUserMapper;
    private final MonthlyClosingMapper monthlyClosingMapper;

    /** 本番DI用。締め済み月は t_monthly_closing を tenant 境界で読む。 */
    @Autowired
    public MonthlyClosingApprovalAdapter(MonthlyClosingService service,
                                         com.fasterxml.jackson.databind.ObjectMapper objectMapper,
                                         ApprovalActionMapper approvalActionMapper,
                                         SysUserMapper sysUserMapper,
                                         MonthlyClosingMapper monthlyClosingMapper) {
        this.service = service;
        this.objectMapper = objectMapper;
        this.approvalActionMapper = approvalActionMapper;
        this.sysUserMapper = sysUserMapper;
        this.monthlyClosingMapper = monthlyClosingMapper;
    }

    /** 既存のadapter直接テストconstructorを維持する。 */
    public MonthlyClosingApprovalAdapter(MonthlyClosingService service,
                                         com.fasterxml.jackson.databind.ObjectMapper objectMapper,
                                         ApprovalActionMapper approvalActionMapper,
                                         SysUserMapper sysUserMapper) {
        this(service, objectMapper, approvalActionMapper, sysUserMapper, null);
    }

    @Override public String requestType() { return "closing.confirm"; }
    @Override public java.util.Set<String> supportedRequestTypes() {
        return java.util.Set.of("closing.confirm", "closing.reopen");
    }

    @Override
    public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        String month = ApprovalPayloads.text(command, "month");
        if (month == null || month.isBlank()) throw BusinessException.of(400, "error.closing.invalidMonth");
        com.ses.dto.closing.MonthlyClosingSummaryDto summary = service.summary(month);
        // freee有効で会計接続が無い締めは申請の時点で理由付きで止める
        // （承認時に初めて失敗して審査中が残らないように / #650）。reopenは照合を要しない。
        if (!"reopen".equals(ApprovalPayloads.text(command, "operation"))
                && summary != null && summary.isAccountingConnectionMissing()) {
            throw BusinessException.of(400, "error.accounting.connectionRequiredForClosing");
        }
        boolean reopenOperation = "reopen".equals(ApprovalPayloads.text(command, "operation"));
        // 締め解除は理由必須（#1146）。API以外の経路からでも理由なし申請を作らせない。
        String reason = ApprovalPayloads.text(command, "reason");
        if (reopenOperation && (reason == null || reason.isBlank())) {
            throw BusinessException.of(400, "error.closing.reopenReasonRequired");
        }
        if (reopenOperation && reason.trim().length() > 500) {
            throw BusinessException.of(400, "error.closing.reopenReasonTooLong");
        }
        List<String> closedMonths = currentClosedMonths();
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("operation", command.getOrDefault("operation", "confirm"));
        payload.put("month", month);
        if (reopenOperation) {
            // 理由はpayloadと差分の両方へ残し、承認画面・履歴で理由・申請者・日時が
            // 一緒に見えるようにする（申請者・日時は承認申請自体に記録される）。
            payload.put("reason", reason.trim());
        }
        payload.put("closedMonths", closedMonths);
        Map<String, Object> diff = new java.util.LinkedHashMap<>();
        diff.put("month", ApprovalPayloads.diff("対象月", month, month));
        // 対象月だけでは締めと締め解除が区別できない（#617）。現在の締め済み月集合から変更前を出す。
        boolean reopen = "reopen".equals(String.valueOf(payload.get("operation")));
        diff.put("status", ApprovalPayloads.diff("締め状態",
                closedMonths.contains(month) ? "締め済" : "未締め", reopen ? "未締め" : "締め済"));
        if (reopen) {
            diff.put("reason", ApprovalPayloads.diff("理由", "", reason.trim()));
        }
        return new ApprovalSnapshot(fingerprint(closedMonths), null, null, payload, diff);
    }

    @Override
    public long currentVersion(Long targetId) {
        return fingerprint(currentClosedMonths());
    }

    /**
     * 適用時と同じ業務検査を申請受付時に行う（#631）。残件のある月の締めや、
     * 締めていない月の締め解除はその場でエラーにして申請を作らない。
     * 承認時の applyApproved も既存service経由で同じ検査を再実行する。
     */
    @Override
    public void validateBeforeRequest(ApprovalSnapshot snapshot) {
        // 適用時と同じ権限を申請時にも求める（#1848）。API以外の経路（差戻しの再提出など）もここを通る。
        String role = com.ses.common.util.SecurityUtils.currentRole();
        if (!"管理者".equals(role) && !"マネージャー".equals(role)) {
            throw BusinessException.of(403, "error.closing.roleDenied");
        }
        Map<String, Object> p = snapshot == null || snapshot.payload() == null ? Map.of() : snapshot.payload();
        String month = ApprovalPayloads.text(p, "month");
        if (month == null || month.isBlank()) {
            throw BusinessException.of(400, "error.closing.invalidMonth");
        }
        if ("reopen".equals(ApprovalPayloads.text(p, "operation"))) {
            String reason = ApprovalPayloads.text(p, "reason");
            if (reason == null || reason.isBlank()) {
                throw BusinessException.of(400, "error.closing.reopenReasonRequired");
            }
            service.validateReopenClosing(month);
        } else {
            service.validateConfirmClosing(month);
        }
    }

    @Override
    public void applyApproved(ApprovalRequest request) {
        Map<String, Object> p = ApprovalPayloads.read(objectMapper, request.getPayloadJson());
        String month = ApprovalPayloads.text(p, "month");
        int round = request.getRoundNo() == null ? 1 : request.getRoundNo();
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (request.getTenantId() == null || !tenantId.equals(request.getTenantId())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        ApprovalAction finalAction = approvalActionMapper.selectLatestApprovalForStep(
                        request.getId(), tenantId, round, request.getCurrentStep());
        if (finalAction == null) {
            throw BusinessException.of(500, "error.approval.approverUnresolved");
        }
        SysUser approver = sysUserMapper.selectByIdAndTenant(finalAction.getApproverUserId(), tenantId);
        if (approver == null || approver.getRole() == null) {
            throw BusinessException.of(500, "error.approval.approverUnresolved");
        }
        // 申請者ではなく、最終承認actionの実行者を既存締めサービスの監査主体へ渡す。
        // 申請者IDを流用すると、申請者単独確定と同じ監査結果になるため禁止する。
        if ("reopen".equals(ApprovalPayloads.text(p, "operation"))) {
            service.reopenClosing(month, finalAction.getApproverUserId(), approver.getRole());
        } else {
            service.confirmClosing(month, finalAction.getApproverUserId(), approver.getRole());
        }
    }

    /** 現在tenantの締め済み月だけを返す。mapper未配線の直接テストでは空集合。 */
    private List<String> currentClosedMonths() {
        if (monthlyClosingMapper == null) {
            return List.of();
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        List<String> months = monthlyClosingMapper.selectClosedMonths(tenantId);
        return months == null ? List.of() : months;
    }

    /** 月集合だけを対象にした安定fingerprint。締め実行者・日時の変更は競合要因にしない。 */
    private long fingerprint(List<String> months) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\n", months).getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest, 0, Long.BYTES).getLong();
        } catch (Exception e) {
            throw new IllegalStateException("締め済み月のversion生成に失敗しました", e);
        }
    }
}
