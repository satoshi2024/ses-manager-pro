package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.dto.InvoiceDetailDto;
import com.ses.dto.invoice.AgingReportDto;
import com.ses.dto.mail.MailDispatchResult;
import com.ses.entity.Invoice;
import com.ses.entity.MailDelivery;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.dto.invoice.InvoicePaymentResponse;

import java.time.LocalDate;
import java.util.List;

public interface InvoiceService extends IService<Invoice> {
    Invoice generate(Long customerId, String billingMonth);
    String generateInvoiceNo(String billingMonth);
    void changeStatus(Long id, String status, LocalDate paidDate);
    void changeBpPaymentStatus(Long id, String status, LocalDate paidDate);
    /** 口座・振込手数料を指定してBP支払ステータスを変更する（#1571）。 */
    default void changeBpPaymentStatus(Long id, String status, LocalDate paidDate,
                                       Long bankAccountId, java.math.BigDecimal bankTransferFee) {
        changeBpPaymentStatus(id, status, paidDate);
    }
    void voidInvoice(Long id);
    /**
     * 送付・取消・状態変更の承認申請を受け付けてよいかを、適用時と同じ条件で確かめる（#1847）。
     * 適用できない申請を作らせないための検査で、データは変更しない。
     */
    void validateApprovalRequest(Long id, String operation, String status);
    InvoiceDetailDto detail(Long id);
    /** 請求書が現在利用者の法人に属することを検証する（顧客法人との一致含む。#1537）。 */
    void assertAccessibleLegalEntity(Long invoiceId);

    // ===== #824 明細・件名・返還 =====
    /** 手入力行（立替・調整）を追加し税率別集計を再計算する。未送付・無入金のみ。 */
    com.ses.entity.InvoiceItem addManualItem(Long invoiceId,
            com.ses.dto.invoice.InvoiceItemCreateRequest request);
    /** 手入力行を削除し税率別集計を再計算する。未送付・無入金のみ。基本／超過／控除行は削除できない。 */
    void deleteManualItem(Long invoiceId, Long itemId);
    /** 件名・備考を更新する。未送付・無入金のみ。 */
    Invoice updateSubject(Long invoiceId, com.ses.dto.invoice.InvoiceSubjectUpdateRequest request);
    /**
     * 送付済以降の請求書に対する返還請求書を別番号で発行する（明細は符号反転）。
     * lines省略時は残額全額、lines指定時は明細単位・金額指定の部分返還（#858-10）。
     * 累計返還が原明細を超える指定は拒否する。全額返還で原請求書は返還済へ閉じ
     * 実績は未請求へ戻る。部分返還では原請求書は一部返還（実効請求額まで入金済みなら
     * 入金済）となり、実績・請求権は残る。返還請求書自体・未送付・返還済の
     * 原請求書には発行できない。
     * 未送付の返還請求書を取り消すと原請求書は残り返還と入金状況から状態を引き直すが、
     * 全額返還の取消で再請求済みの実績がある場合は取消できない（二重請求防止）。
     * rebillExcluded（純粋取消）は全額返還のときだけ指定でき、実績を締め未請求
     * チェックと請求生成から外す（#858-11）。
     */
    Invoice createReturnInvoice(Long invoiceId, com.ses.dto.invoice.InvoiceReturnRequest request);
    /** 送付プレビューの警告（i18nキー）。登録番号未設定など。送付は止めない。 */
    List<String> deliveryWarnings(Long invoiceId);
    /** 請求書一覧（顧客名付き）。絞り込み条件は呼び出し側で組み立てる。 */
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.invoice.InvoiceListDto> pageForList(
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<Invoice> page,
            com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Invoice> query);

    // ===== 債権管理（ar-management / P2） =====
    /** 入金を登録し、消込ステータスを再計算する（過入金・取消済み請求書は拒否）。 */
    InvoicePaymentResponse addPayment(Long invoiceId, InvoicePaymentCreateRequest request);
    /**
     * 入金を削除し、消込ステータスを再計算する。入金消込（FR-09）で作られた入金なら入金明細を未消込へ戻し、
     * freeeへの反映を後始末する。freee側で手動の対応が要るときは結果の warnings に注意（message key）を返す。
     */
    com.ses.dto.invoice.InvoicePaymentDeleteResult deletePayment(Long invoiceId, Long paymentId);
    /** 取消理由付きで入金を非破壊取消する（#1570）。 */
    default com.ses.dto.invoice.InvoicePaymentDeleteResult deletePayment(Long invoiceId, Long paymentId, String reason) {
        return deletePayment(invoiceId, paymentId);
    }
    /** 請求書の入金履歴を入金日昇順で返す（有効行のみ）。 */
    List<InvoicePaymentResponse> listPayments(Long invoiceId);
    /** 請求書の入金履歴を返す。includeCancelled=true の場合は取消済み行も含める（#1570）。 */
    default List<InvoicePaymentResponse> listPayments(Long invoiceId, boolean includeCancelled) {
        return listPayments(invoiceId);
    }
    /** 顧客×経過区分の未回収エイジングレポート。 */
    AgingReportDto aging(LocalDate asOf);
    /** エイジング表の1セル（顧客×区分×基準日）を構成する請求書明細を返す（R3R-22）。 */
    List<com.ses.dto.invoice.InvoiceBalanceDto> agingDetail(Long customerId, String bucket, LocalDate asOf);
    /**
     * 督促画面で送る前に見る請求額・入金済み・残高（#1512）。
     * 範囲（tenant・組織・担当）は請求書一覧・エイジングと同じで、範囲外は返さない。
     * 残高0（入金済み等）も返す。
     */
    List<com.ses.dto.invoice.InvoiceBalanceDto> reminderBalances(List<Long> invoiceIds);
    /** 期限超過請求書への督促メールを送信する。 */
    MailDispatchResult sendReminder(Long invoiceId, Long templateId);
    /** 有効な顧客担当者を明示して督促メールを送信する。 */
    default MailDispatchResult sendReminder(Long invoiceId, Long templateId, Long contactId) {
        return sendReminder(invoiceId, templateId);
    }

    /**
     * 督促メールを送信する（#1217）。
     * contactId 明示時はその担当者、useLegacyRecipient=true のときは顧客の旧連絡先、
     * どちらでもないときは主担当→旧連絡先の順で宛先を決める（一括督促と同じ決定）。
     */
    default MailDispatchResult sendReminder(Long invoiceId, Long templateId, Long contactId,
                                            boolean useLegacyRecipient) {
        return sendReminder(invoiceId, templateId, contactId);
    }
    List<MailDelivery> listReminders(Long invoiceId);
    List<com.ses.dto.mail.BulkReminderRowResult> sendReminders(List<Long> invoiceIds, Long templateId, LocalDate asOf);

    /**
     * 請求書が督促対象（未入金で期限超過）か判定する（A7-12）。
     */
    static boolean isOverdue(String status, LocalDate dueDate, LocalDate targetDate) {
        if (!("送付済".equals(status) || "一部入金".equals(status) || "一部返還".equals(status))) {
            return false;
        }
        return dueDate != null && dueDate.isBefore(targetDate);
    }

    /**
     * 一覧用：支払期限超過(未入金かつ期限日 < 今日)のみに絞り込む（A7-12）。
     */
    static void applyOverdueFilter(com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Invoice> query) {
        query.in("status", "送付済", "一部入金", "一部返還")
             .isNotNull("due_date")
             .lt("due_date", java.time.LocalDate.now())
             .and(w -> w.isNull("invoice_type").or().ne("invoice_type", "RETURN"));
    }
}
