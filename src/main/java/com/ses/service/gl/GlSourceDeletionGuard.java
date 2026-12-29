package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 取り消されていない確定仕訳がある業務の行（請求・BP支払・経費）を消させない（AC-15 #1579）。
 *
 * <p>消すと、仕訳から元の取引をたどれなくなる（電子帳簿保存法 一問一答 問19）。先に業務の取消で仕訳を取り消すこと。
 * 会計帳簿のスイッチが OFF の間は何もしない。</p>
 */
@Service
@RequiredArgsConstructor
public class GlSourceDeletionGuard {

    private final GeneralLedgerProperties properties;
    private final GlEntryMapper entryMapper;

    public void assertInvoiceDeletable(Long invoiceId) {
        if (invoiceId != null && properties.isEnabled()) {
            String tenantId = AccountingTenantContextHolder.requireTenantContext();
            reject(entryMapper.countLiveBySource(tenantId, GlAutoPostingService.SRC_INVOICE, invoiceId)
                    + entryMapper.countLiveBySource(tenantId, GlAutoPostingService.SRC_INVOICE_PAYMENT, invoiceId)
                    // 返還請求書の仕訳は元の請求書のIDを source_id に持ち、返還請求書のIDは event 側に持つ。
                    + entryMapper.countLiveBySourceEvent(tenantId, GlAutoPostingService.SRC_INVOICE_RETURN,
                            "RETURN:" + invoiceId));
        }
    }

    public void assertBpPaymentDeletable(Long bpPaymentId) {
        if (bpPaymentId != null && properties.isEnabled()) {
            reject(entryMapper.countLiveBySource(AccountingTenantContextHolder.requireTenantContext(),
                    GlAutoPostingService.SRC_BP_PAYMENT, bpPaymentId));
        }
    }

    public void assertExpenseDeletable(Long expenseRequestId) {
        if (expenseRequestId != null && properties.isEnabled()) {
            reject(entryMapper.countLiveBySource(AccountingTenantContextHolder.requireTenantContext(),
                    GlAutoPostingService.SRC_EXPENSE_REQUEST, expenseRequestId));
        }
    }

    private static void reject(long livePostings) {
        if (livePostings > 0) {
            throw BusinessException.of(409, "error.gl.source.postedCannotDelete");
        }
    }
}
