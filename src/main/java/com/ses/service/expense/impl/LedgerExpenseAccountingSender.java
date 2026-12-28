package com.ses.service.expense.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseAccountingJob;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.gl.GlPostingRequest;
import com.ses.entity.gl.GlSetting;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.gl.GlPostingRequestMapper;
import com.ses.mapper.gl.GlSettingMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.expense.ExpenseAccountingSender;
import com.ses.service.gl.GlAutoPostingService;
import com.ses.service.gl.GlEntryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * 自社帳簿（{@code expense.accounting.provider=ledger}）向け経費連携sender（#1572）。
 * freeeを使わずに承認済経費を {@code t_gl_entry} へ計上し、確定できたら {@code 会計連携済} へ進める。
 */
@Component
@RequiredArgsConstructor
public class LedgerExpenseAccountingSender implements ExpenseAccountingSender {

    public static final String PROVIDER_NAME = "ledger";

    private final GeneralLedgerProperties generalLedgerProperties;
    private final GlAutoPostingService glAutoPostingService;
    private final GlPostingRequestMapper postingRequestMapper;
    private final GlSettingMapper settingMapper;
    private final GlEntryService glEntryService;
    private final EngineerMapper engineerMapper;

    @Override
    public String providerName() {
        return PROVIDER_NAME;
    }

    @Override
    public SendResult send(ExpenseRequest expense, ExpenseAccountingJob job) {
        if (!generalLedgerProperties.isEnabled()) {
            return new SendResult(false, null, "GL_DISABLED");
        }
        String tenantId = job != null && job.getTenantId() != null
                ? job.getTenantId()
                : AccountingTenantContextHolder.requireTenantContext();
        Engineer eng = expense.getEngineerId() == null ? null
                : engineerMapper.selectByIdForTenant(expense.getEngineerId(), tenantId);
        Long entityId = eng == null ? null : eng.getLegalEntityId();
        if (entityId == null) {
            return new SendResult(false, null, "LEGAL_ENTITY_MISSING");
        }

        // 自動仕訳開始日より前の経費は対象外として完了扱い（支払済へ進める。中6）
        GlSetting setting = settingMapper.selectLatest(tenantId, entityId);
        if (setting != null && expense.getExpenseDate() != null) {
            LocalDate start = setting.getAutoPostingStartDate() != null
                    ? setting.getAutoPostingStartDate() : setting.getBookkeepingStartDate();
            if (start != null && expense.getExpenseDate().isBefore(start)) {
                return new SendResult(true, "GL-OUT-OF-SCOPE", null);
            }
        }

        // 既に確定仕訳が作られている場合はそのまま成功（二重計上防止）
        List<Long> existingEntries = glEntryService.findActiveEntryIdsBySource(
                tenantId, entityId, GlAutoPostingService.SRC_EXPENSE_REQUEST,
                expense.getId(), List.of(GlAutoPostingService.EVT_EXPENSE_APPROVED));
        if (!existingEntries.isEmpty()) {
            return new SendResult(true, "GL-" + existingEntries.get(0), null);
        }

        GlPostingRequest latest = postingRequestMapper.selectOne(new LambdaQueryWrapper<GlPostingRequest>()
                .eq(GlPostingRequest::getTenantId, tenantId)
                .eq(GlPostingRequest::getSourceType, GlAutoPostingService.SRC_EXPENSE_REQUEST)
                .eq(GlPostingRequest::getSourceId, expense.getId())
                .eq(GlPostingRequest::getSourceEvent, GlAutoPostingService.EVT_EXPENSE_APPROVED)
                .orderByDesc(GlPostingRequest::getEventSeq)
                .last("LIMIT 1"));
        if (latest == null) {
            Long reqId = glAutoPostingService.enqueue(tenantId, entityId,
                    GlAutoPostingService.SRC_EXPENSE_REQUEST, expense.getId(),
                    GlAutoPostingService.EVT_EXPENSE_APPROVED, expense.getExpenseDate(), null, null);
            if (reqId == null) {
                return new SendResult(false, null, "GL_ENQUEUE_FAILED");
            }
            latest = glAutoPostingService.dispatchRequest(reqId);
        } else if ("PENDING".equals(latest.getStatus())) {
            latest = glAutoPostingService.dispatchRequest(latest.getId());
        }

        if (latest == null) {
            return new SendResult(false, null, PENDING);
        }
        return switch (latest.getStatus()) {
            case "POSTED" -> new SendResult(true, "GL-" + latest.getEntryId(), null);
            // STOPPED は試行回数を消費しない PENDING とし、管理者が科目・設定を直して仕訳作成したら完了させる（中6）
            case "PENDING", "PROCESSING", "STOPPED" -> new SendResult(false, null, PENDING);
            case "SKIPPED" -> "BEFORE_START_DATE".equals(latest.getReasonCode())
                    ? new SendResult(true, "GL-OUT-OF-SCOPE", null)
                    : new SendResult(false, null, "GL_POSTING_" + latest.getStatus());
            default -> new SendResult(false, null, "GL_POSTING_" + latest.getStatus());
        };
    }
}
