package com.ses.service.integration;

import java.util.Set;

/**
 * freee会計へ書き込む連携ジョブ種別の分類（#1574 段8 送信停止の対象範囲）。
 *
 * <p>対象は会計接続（accounting）経由で freee会計の取引・決済・消込を変更する
 * ジョブだけである。給与・勤怠（payroll接続、`FreeePayrollApiController` /
 * `FreeeAttendanceProvider`）は {@code t_integration_job} を使わず、切り替え後も
 * freee人事労務を使い続ける前提のため対象外（#1574 の範囲外）。</p>
 *
 * <ul>
 *   <li>現行の作成経路がある種別: SALES_INVOICE_SYNC / SALES_INVOICE_CANCEL /
 *       BP_PURCHASE_SYNC / EXPENSE_DEAL_SYNC / PAYMENT_SYNC（支払同期）/
 *       DEPOSIT_RECONCILE_SYNC</li>
 *   <li>旧種別名・取消マトリクスにだけ残る種別: PURCHASE_DEAL_SYNC
 *       （BP仕入の旧名、Workerが処理する）/ PURCHASE_PAYMENT_SYNC /
 *       EXPENSE_PAYMENT_SYNC（支払同期の旧名）。切り替え前に滞留した行が
 *       切り替え後に freee へ送られないよう、分類には含める</li>
 * </ul>
 *
 * <p>SALES_INVOICE_CANCEL も対象に含める。取消は freee取引の削除という書き込みであり、
 * 切り替え後の freee は正式な帳簿ではないため、SES側の取消は自社帳簿の反対仕訳で
 * 表す。freee側に残る取引は保存（アーカイブ）対象として扱う。</p>
 */
public final class FreeeAccountingJobTypes {

    /** 送信停止で拒否・取消する理由のエラーコード（ジョブの error_code に残る）。 */
    public static final String STOPPED_ERROR_CODE = "GL_SWITCHED_FREEE_STOPPED";

    /** 送信停止の利用者向け文言キー。 */
    public static final String STOPPED_MESSAGE_KEY = "error.gl.switch.freeeStopped";

    private static final Set<String> ACCOUNTING_JOB_TYPES = Set.of(
            "SALES_INVOICE_SYNC",
            "SALES_INVOICE_CANCEL",
            "BP_PURCHASE_SYNC",
            "PURCHASE_DEAL_SYNC",
            "EXPENSE_DEAL_SYNC",
            "PAYMENT_SYNC",
            "PURCHASE_PAYMENT_SYNC",
            "EXPENSE_PAYMENT_SYNC",
            "DEPOSIT_RECONCILE_SYNC");

    private FreeeAccountingJobTypes() {
    }

    /** freee会計への送信停止対象のジョブ種別か。未知の種別・null は対象外。 */
    public static boolean isFreeeAccountingJobType(String jobType) {
        return jobType != null && ACCOUNTING_JOB_TYPES.contains(jobType);
    }
}
