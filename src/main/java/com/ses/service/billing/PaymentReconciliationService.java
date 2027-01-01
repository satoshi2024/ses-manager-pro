package com.ses.service.billing;

import com.ses.dto.reconciliation.PendingDepositDto;
import com.ses.dto.reconciliation.ReconciliationFetchResultDto;
import com.ses.dto.reconciliation.ReconciliationInvoiceOptionDto;

import java.time.LocalDate;
import java.util.List;

/**
 * 入金消込の半自動化（FR-09）。
 * freee経由で銀行入金明細を取得し、請求書（未入金/一部入金）に金額・振込名義・時期で突合する。
 * 高信頼一致（金額一致＋名義一致）は自動消込、それ以外は候補提示または保留とし、
 * 最終確定は必ず人（{@link #apply}）が行う。
 */
public interface PaymentReconciliationService {

    /**
     * freeeから入金明細を取得し、新規分を保存した上で未消込分の突合・自動消込を行う。
     * @param from 開始日（null可・省略時は直近30日）
     * @param to   終了日（null可・省略時は当日）
     */
    ReconciliationFetchResultDto fetchAndReconcile(LocalDate from, LocalDate to);

    /**
     * 口座を指定して取得する（#1573）。口座の取込元（freee/CSV）で取得経路を切り替える。
     * 口座未指定は従来どおり freee から取得する。
     */
    default ReconciliationFetchResultDto fetchAndReconcile(LocalDate from, LocalDate to, Long bankAccountId) {
        return fetchAndReconcile(from, to);
    }

    /** 入金消込の口座選択肢（法人の口座と取込元）。 */
    default java.util.List<com.ses.dto.reconciliation.DepositAccountOptionDto> listDepositAccounts() {
        return java.util.List.of();
    }

    /** 未消込の入金一覧を、突合候補（信頼度順）付きで返す。 */
    List<PendingDepositDto> listPending();

    /** 手動消込の選択肢。入金済・残高0を除いた未回収請求書だけを返す（#422）。 */
    List<ReconciliationInvoiceOptionDto> listInvoiceOptions();

    /** 入金を指定の請求書へ手動で消込確定する（候補提示からの選択・保留の手動割当の両方に使用）。 */
    void apply(Long depositId, Long invoiceId);

    /**
     * 顧客が差し引いた振込手数料を指定して手動で消込確定する（#1709）。
     * 手数料は0以上の整数で、入金額＋手数料が請求書残高を超える場合は拒否する。
     * fee が null の場合は0円として扱う。
     */
    default void apply(Long depositId, Long invoiceId, java.math.BigDecimal fee) {
        apply(depositId, invoiceId);
    }

    /**
     * 自動消込（金額・名義の完全一致が1件だけの場合）。手動消込と違い、
     * 振込名義の学習（#1712）は行わない。
     */
    default void applyAutomatically(Long depositId, Long invoiceId) {
        apply(depositId, invoiceId);
    }
}
