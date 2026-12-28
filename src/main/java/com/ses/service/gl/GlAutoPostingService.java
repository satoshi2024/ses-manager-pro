package com.ses.service.gl;

import com.ses.dto.gl.GlAutoPostingDtos.BackfillResult;
import com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest;
import com.ses.dto.gl.GlAutoPostingDtos.ExpenseAccountingConfirmRequest;
import com.ses.dto.gl.GlAutoPostingDtos.ExpenseCategorySaveRequest;
import com.ses.dto.gl.GlAutoPostingDtos.FreeeSalesDateDiffView;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRequestView;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRuleUpdateRequest;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRuleView;
import com.ses.entity.BpPayment;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.gl.GlExpenseCategory;
import com.ses.entity.gl.GlPostingRequest;

import java.time.LocalDate;
import java.util.List;

/** 自動仕訳（#1570 / #1571 / #1572）の共通基盤サービス。 */
public interface GlAutoPostingService {

    String SRC_INVOICE = "INVOICE";
    String SRC_INVOICE_RETURN = "INVOICE_RETURN";
    String SRC_INVOICE_PAYMENT = "INVOICE_PAYMENT";
    String SRC_INVOICE_PAYMENT_TRANSFER = "INVOICE_PAYMENT_TRANSFER";
    String SRC_BP_PAYMENT = "BP_PAYMENT";
    String SRC_EXPENSE_REQUEST = "EXPENSE_REQUEST";

    String EVT_INVOICE_SENT = "INVOICE_SENT";
    String EVT_INVOICE_UNSENT = "INVOICE_UNSENT";
    String EVT_INVOICE_RETURN_SENT = "INVOICE_RETURN_SENT";
    String EVT_INVOICE_PAYMENT_RECEIVED = "INVOICE_PAYMENT_RECEIVED";
    String EVT_INVOICE_PAYMENT_CANCELLED = "INVOICE_PAYMENT_CANCELLED";
    String EVT_INVOICE_PAYMENT_TRANSFERRED = "INVOICE_PAYMENT_TRANSFERRED";

    String EVT_BP_ACCRUED = "BP_PAYMENT_ACCRUED";
    String EVT_BP_ACCRUAL_CANCELLED = "BP_PAYMENT_ACCRUAL_CANCELLED";
    String EVT_BP_ACCRUAL_REPLACE = "BP_PAYMENT_ACCRUAL_REPLACE";
    String EVT_BP_PAID = "BP_PAYMENT_PAID";
    String EVT_BP_PAID_CANCELLED = "BP_PAYMENT_PAID_CANCELLED";

    String EVT_EXPENSE_APPROVED = "EXPENSE_APPROVED";
    String EVT_EXPENSE_APPROVAL_CANCELLED = "EXPENSE_APPROVAL_CANCELLED";
    String EVT_EXPENSE_APPROVAL_REPLACE = "EXPENSE_APPROVAL_REPLACE";
    String EVT_EXPENSE_PAID = "EXPENSE_PAID";
    String EVT_EXPENSE_PAID_CANCELLED = "EXPENSE_PAID_CANCELLED";

    /**
     * 業務更新と同一トランザクション内で仕訳依頼を記録し、commit後に即時実行する。
     * スイッチOFF時・自動仕訳開始日より前の業務データは何もしない。
     * 例外を業務側へ伝播させず、業務操作を失敗させない。
     */
    Long enqueue(String tenantId, Long legalEntityId,
                 String sourceType, Long sourceId, String sourceEvent,
                 LocalDate dateHint, String payloadJson, Long actorId);

    /** 仕訳依頼を即時処理する（REQUIRES_NEW相当）。処理後の依頼エンティティを返す。 */
    GlPostingRequest dispatchRequest(Long requestId);

    /** スケジューラ用: テナント内の未処理（PENDING）依頼を最大 limit 件処理する。 */
    int processPendingForTenant(String tenantId, int limit);

    /** 止まった依頼・pending行を再実行する。 */
    PostingRequestView retryRequest(Long requestId);

    PostingRequestView retryPendingItem(Long pendingId);

    List<PostingRequestView> listRecentRequests(Long legalEntityId, int limit);

    List<PostingRuleView> listPostingRules(Long legalEntityId);

    PostingRuleView updatePostingRule(String ruleCode, PostingRuleUpdateRequest request);

    /** 期首など過去分の確定済み業務データを日付順・冪等にまとめて仕訳化する。 */
    BackfillResult backfill(Long legalEntityId, LocalDate fromDate, LocalDate toDate);

    /** 送信済みfreee売上取引のissueDateと売上計上日ルールとの差異一覧（自動変更しない）。 */
    List<FreeeSalesDateDiffView> findFreeeSalesDateDiffs(Long legalEntityId);

    /** スイッチON時に freee 送信日付として使う計上日を解決（失敗・OFF時は null を返し呼び出し側で issuedDate を維持）。 */
    LocalDate resolveFreeeSalesIssueDateIfEnabled(com.ses.entity.Invoice invoice);

    /** BP支払の税額・登録状況・自社支払フラグ・支払口座/手数料を確定更新し、自動仕訳を原子的に差し替える（#1571）。 */
    BpPayment updateBpPaymentTax(Long id, BpPaymentTaxUpdateRequest req);

    /** 経費種別と勘定科目の対応マスタを追加する（#1572）。 */
    GlExpenseCategory createExpenseCategory(ExpenseCategorySaveRequest req);

    /** 経費の会計情報を確定更新し、計上済み仕訳があれば原子的に差し替える（#1572）。 */
    ExpenseRequest confirmExpenseAccounting(Long id, ExpenseAccountingConfirmRequest req);
}
