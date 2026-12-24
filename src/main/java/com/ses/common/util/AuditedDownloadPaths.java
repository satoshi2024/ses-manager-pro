package com.ses.common.util;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * file の download として監査する path（{@code ApiAuditFilter} の download の判定）。
 *
 * <p>{@code ApiAuditFilter}（download の監査 {@code FILE_DOWNLOAD}・{@code FILE_DOWNLOAD_REJECTED}）と、backup の書込み静止の
 * 要求の分類（{@code BackupQuiesceRequestClassifier}。静止中の download は 503。RB-QUIESCE U-10）が同じ判定を使うため、
 * 1 か所にまとめる。判定には復号・正規化済みのアプリ内 path（{@link RequestPaths#pathWithinApplication}）を渡す。
 */
public final class AuditedDownloadPaths {

    private static final Pattern CONTRACT_DOCUMENT_ARTIFACT = Pattern.compile("/api/contract-documents/\\d+/artifacts/\\w+");
    private static final Pattern SALES_ORDER_DOCUMENT = Pattern.compile("/api/sales-orders/\\d+/documents/\\d+/download");
    private static final Pattern SALES_ORDER_ACKNOWLEDGEMENT =
            Pattern.compile("/api/sales-orders/\\d+/acknowledgement-pdf/download");
    private static final Pattern ACCEPTANCE_DOCUMENT = Pattern.compile("/api/acceptances/\\d+/document/download");
    private static final Pattern MY_CHANGE_REQUEST_ATTACHMENT = Pattern.compile("/api/my/change-requests/\\d+/attachment");
    private static final Pattern ENGINEER_CHANGE_REQUEST_ATTACHMENT =
            Pattern.compile("/api/engineer-change-requests/\\d+/attachment");

    /**
     * 一覧・集計の出力（CSV / Excel / ZIP。#1226）。
     *
     * <p>単体ファイルの download と違い、全員分の氏名・単価等がまとめて出るため監査対象にする。
     * 「export を含む URL」といった広い判定にすると通常の画面・API（状態照会等）まで監査してしまうため、
     * 実在する出力 endpoint を明示列挙する。新しい出力 endpoint を足すときはここにも足すこと
     * （{@code AuditedDownloadPathsTest} が列挙を固定する）。
     */
    private static final Set<String> EXPORT_PATHS = Set.of(
            "/api/engineers/export",
            "/api/engineers/export-csv",
            "/api/projects/export-csv",
            "/api/contracts/export",
            "/api/audit-logs/export.csv",
            "/api/documents/export/zip",
            "/api/assets/export",
            "/api/external-accounts/export.csv",
            "/api/certification-learning-gap/export",
            "/api/my/certification-learning-gap/export",
            "/api/management-accounting/export",
            "/api/management-accounting/budgets/csv-template",
            "/api/work-records/attendance/sync/export-csv",
            "/api/invoices/aging-export",
            "/api/accounting/csv-export",
            "/api/cashflow/export",
            "/api/dashboard/revenue-export",
            "/api/dispatch-management/margin/wages/csv-template");

    /** ID を含む出力・帳票 PDF の path（#1226。{@code /download} で終わらない物）。 */
    private static final Pattern EXPORT_WITH_ID = Pattern.compile(
            "/api/engineers/\\d+/skill-sheet\\.(pdf|xlsx)"
                    + "|/api/customers/\\d+/contacts/export"
                    + "|/api/approval/requests/\\d+/export"
                    + "|/api/dispatch-management/annual-report/snapshots/\\d+/excel"
                    + "|/api/dispatch-management/margin/snapshots/\\d+/export"
                    + "|/api/bp-orders/\\d+/pdf"
                    + "|/api/portal/bp/orders/\\d+/pdf"
                    + "|/api/invoices/\\d+/pdf"
                    + "|/api/quotations/\\d+/pdf"
                    + "|/api/work-records/\\d+/report\\.pdf"
                    + "|/api/my/timesheet/\\d+/report\\.pdf"
                    + "|/api/my/expenses/\\d+/receipt"
                    + "|/api/management-reports/deliveries/\\d+/preview");

    private AuditedDownloadPaths() {
    }

    /** GET で呼ぶと file の download として監査する path か。 */
    public static boolean isDownloadUri(String uri) {
        if (uri == null) {
            return false;
        }
        return uri.startsWith("/api/files/")
                || uri.endsWith("/download") || uri.contains("/download/")
                || CONTRACT_DOCUMENT_ARTIFACT.matcher(uri).matches()
                || SALES_ORDER_DOCUMENT.matcher(uri).matches()
                || SALES_ORDER_ACKNOWLEDGEMENT.matcher(uri).matches()
                || ACCEPTANCE_DOCUMENT.matcher(uri).matches()
                || MY_CHANGE_REQUEST_ATTACHMENT.matcher(uri).matches()
                || ENGINEER_CHANGE_REQUEST_ATTACHMENT.matcher(uri).matches()
                || EXPORT_PATHS.contains(uri)
                || EXPORT_WITH_ID.matcher(uri).matches();
    }
}
