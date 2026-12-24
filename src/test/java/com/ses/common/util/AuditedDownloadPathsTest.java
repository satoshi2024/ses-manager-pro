package com.ses.common.util;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RB-QUIESCE BWQ-005: {@code ApiAuditFilter} から移した download の判定が、移す前の規則と同じであること（監査と静止中の 503 が
 * 同じ path を download とみなす。U-10）。
 */
class AuditedDownloadPathsTest {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "/api/files/abc.pdf,                                  true",
            "/api/files/,                                         true",
            "/api/contracts/1/pdf/download,                       true",
            "/api/invoices/download/2026-11,                      true",
            "/api/contract-documents/12/artifacts/signed,         true",
            "/api/sales-orders/1/documents/2/download,            true",
            "/api/sales-orders/1/acknowledgement-pdf/download,    true",
            "/api/acceptances/9/document/download,                true",
            "/api/my/change-requests/3/attachment,                true",
            "/api/engineer-change-requests/4/attachment,          true",
            "/api/files,                                          false",
            "/api/acceptances/9/document,                         false",
            "/api/contract-documents/x/artifacts/signed,          false",
            "/api/my/change-requests/3/attachment/extra,          false",
            "/api/engineers,                                      false",
            "/downloads,                                          false",
            // #1226: 一覧・集計の出力（全員分がまとめて出る物）も監査する
            "/api/engineers/export,                               true",
            "/api/engineers/export-csv,                           true",
            "/api/engineers/7/skill-sheet.xlsx,                   true",
            "/api/engineers/7/skill-sheet.pdf,                    true",
            "/api/contracts/export,                               true",
            "/api/customers/3/contacts/export,                    true",
            "/api/audit-logs/export.csv,                          true",
            "/api/documents/export/zip,                           true",
            "/api/assets/export,                                  true",
            "/api/external-accounts/export.csv,                   true",
            "/api/certification-learning-gap/export,              true",
            "/api/management-accounting/export,                   true",
            "/api/work-records/attendance/sync/export-csv,        true",
            "/api/invoices/aging-export,                          true",
            // #1226: 同型の出力（検索で列挙した物）
            "/api/projects/export-csv,                            true",
            "/api/accounting/csv-export,                          true",
            "/api/approval/requests/9/export,                     true",
            "/api/cashflow/export,                                true",
            "/api/dashboard/revenue-export,                       true",
            "/api/dispatch-management/annual-report/snapshots/4/excel, true",
            "/api/dispatch-management/margin/snapshots/4/export,  true",
            "/api/dispatch-management/margin/wages/csv-template,  true",
            "/api/management-accounting/budgets/csv-template,     true",
            "/api/my/certification-learning-gap/export,           true",
            "/api/bp-orders/5/pdf,                                true",
            "/api/portal/bp/orders/5/pdf,                         true",
            "/api/invoices/6/pdf,                                 true",
            "/api/quotations/6/pdf,                               true",
            "/api/work-records/6/report.pdf,                      true",
            "/api/my/timesheet/6/report.pdf,                      true",
            "/api/my/expenses/6/receipt,                          true",
            "/api/management-reports/deliveries/6/preview,        true",
            // 通常の画面・APIは監査しない（出力URLの明示列挙であること）
            "/api/engineers/7,                                    false",
            "/api/contracts/7,                                    false",
            "/api/documents,                                      false",
            "/api/documents/7,                                    false",
            "/api/customers/3/contacts,                           false",
            "/api/audit-logs,                                     false",
            "/api/invoices/aging,                                 false",
            "/api/dashboard/summary,                              false",
            "/api/my/profile/skill-sheet,                         false",
            "/api/engineers/7/skill-sheet,                        false",
            "/api/engineers/export/extra,                         false",
            "/api/engineers/export-status,                        false",
            "/document/list,                                      false"
    })
    void downloadとして監査するpathを判定する(String path, boolean expected) {
        assertThat(AuditedDownloadPaths.isDownloadUri(path)).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void nullはdownloadではない() {
        assertThat(AuditedDownloadPaths.isDownloadUri(null)).isFalse();
    }
}
