package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #941: 単価・金額・日数・件数の数値列が左寄せで桁がそろわない一覧
 * （BP要員空き・要員・分析・資格学習ほか11画面）の守衛。
 *
 * <p>付け方は既存の右寄せ画面（見積・請求など）と同じ {@code text-end} に
 * 共通CSSの {@code tabular-nums}（等幅数字）を添える形に統一する。
 * 見出し（テンプレート）とセル（JS生成）の両方を固定する。
 * ID・番号・バージョンの列は左寄せのままであることも固定する。
 * 実際の桁そろえ表示はブラウザ検証が必要。</p>
 */
class Issue941NumericColumnAlignContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Pattern TH = Pattern.compile("<th(?=[\\s>])([^>]*)>");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    /** 指定 i18n キーを表示する見出しタグの属性文字列（無ければ空文字）。 */
    private static String thAttrs(String html, String messageKey) {
        Matcher matcher = TH.matcher(html);
        while (matcher.find()) {
            if (matcher.group(1).contains("#{" + messageKey + "}")) {
                return matcher.group(1);
            }
        }
        return "";
    }

    private static void assertNumericHeaders(String template, List<String> messageKeys)
            throws IOException {
        String html = read(template);
        for (String key : messageKeys) {
            assertThat(thAttrs(html, key))
                    .as("%s の数値列見出し %s は右寄せ＋等幅数字", template, key)
                    .contains("text-end")
                    .contains("tabular-nums");
        }
    }

    private static void assertJsNumericCells(Map<String, List<String>> snippetsByFile)
            throws IOException {
        for (Map.Entry<String, List<String>> entry : snippetsByFile.entrySet()) {
            String js = read(entry.getKey());
            for (String snippet : entry.getValue()) {
                assertThat(js)
                        .as("%s の数値セルは右寄せ＋等幅数字: %s", entry.getKey(), snippet)
                        .contains(snippet);
            }
        }
    }

    @Test
    void 共通CSSに等幅数字の決めがある_941() throws IOException {
        String css = read("static/css/common.css");
        assertThat(css).contains(".tabular-nums {", "font-variant-numeric: tabular-nums;");
        // 既に text-end の数値セル（請求・給与など既存の右寄せ画面）も等幅数字になる
        assertThat(css).contains(".table th.text-end,", ".table td.text-end {");
    }

    @Test
    void 指摘11画面の数値列見出しは右寄せ_941() throws IOException {
        assertNumericHeaders("templates/bp-availability/list.html",
                List.of("bpAvailability.field.unitPrice"));
        assertNumericHeaders("templates/engineer/list.html",
                List.of("engineer.experience", "engineer.expectedPrice",
                        "engineerFollowup.filterRiskLevel"));
        assertNumericHeaders("templates/analytics/index.html",
                List.of("analytics.table.benchDays", "analytics.table.price"));
        assertNumericHeaders("templates/certification-learning-skill-gap/list.html",
                List.of("certGap.col.certifications", "certGap.col.trainings",
                        "certGap.course.cost"));
        assertNumericHeaders("templates/work-record/list.html",
                List.of("workRecord.pending.daysPending", "workRecord.table.settlementRange",
                        "workRecord.table.actualHours", "workRecord.table.billingAmount",
                        "workRecord.table.paymentAmount"));
        assertNumericHeaders("templates/lifecycle/templates.html",
                List.of("lifecycle.templates.col.taskCount"));
        assertNumericHeaders("templates/asset/inventory.html",
                List.of("asset.inventory.col.totalAssets", "asset.inventory.col.matched",
                        "asset.inventory.col.discrepancy", "asset.inventory.col.missing"));
        assertNumericHeaders("templates/accounting/integration.html",
                List.of("accounting.table.attempts", "accounting.table.internalAmount",
                        "accounting.table.externalAmount"));
        assertNumericHeaders("templates/portal-admin/list.html",
                List.of("portalAdmin.orgs.userCount"));
        assertNumericHeaders("templates/bp-company/list.html",
                List.of("bpCompany.col.rating"));
    }

    @Test
    void 指摘11画面の数値セルはJS生成でも右寄せ_941() throws IOException {
        assertJsNumericCells(Map.ofEntries(
                Map.entry("static/js/modules/bp-availability.js", List.of(
                        "<td class=\"text-end tabular-nums text-nowrap\">${row.unitPrice")),
                Map.entry("static/js/modules/engineer.js", List.of(
                        "<td class=\"text-end tabular-nums text-nowrap\">${expStr}</td>",
                        "<td class=\"text-end tabular-nums text-nowrap\">${priceStr}</td>",
                        "<td class=\"text-end tabular-nums text-nowrap\">${eng.retentionHighRisk")),
                Map.entry("static/js/modules/analytics.js", List.of(
                        "<td class=\"py-3 text-end tabular-nums text-nowrap\">${priceStr}</td>")),
                Map.entry("static/js/modules/certification-learning-skill-gap.js", List.of(
                        "'<td class=\"text-end tabular-nums\">' + esc(t('certGap.count'",
                        "<td class=\"text-end tabular-nums text-nowrap\">' + esc(item.costJpy")),
                Map.entry("static/js/modules/work-record.js", List.of(
                        "<td class=\"text-end tabular-nums text-nowrap\">${SES.i18n.t('workRecord.pending.daysValue'",
                        "text-end tabular-nums actual-hours-input")),
                Map.entry("static/js/modules/lifecycle.js", List.of(
                        "<td class=\"text-theme text-end tabular-nums text-nowrap\">")),
                Map.entry("static/js/modules/asset-inventory.js", List.of(
                        "<td class=\"text-end tabular-nums\"><span class=\"badge",
                        "<td class=\"text-success fw-bold text-end tabular-nums\">${r.matchedCount}</td>",
                        "<td class=\"text-warning fw-bold text-end tabular-nums\">${r.discrepancyCount}</td>",
                        "<td class=\"text-danger fw-bold text-end tabular-nums\">${r.missingCount}</td>")),
                Map.entry("static/js/modules/accounting-integration.js", List.of(
                        "<td class=\"text-end tabular-nums text-nowrap\">${j.attemptCount || 0}</td>",
                        "<td class=\"text-end tabular-nums text-nowrap\">${it.internalAmount",
                        "<td class=\"text-end tabular-nums text-nowrap\">${it.externalAmount")),
                Map.entry("static/js/modules/portal-admin.js", List.of(
                        "'</td><td class=\"text-end tabular-nums\">' + esc(org.userCount")),
                Map.entry("static/js/modules/bp-company.js", List.of(
                        "<td class=\"text-end tabular-nums text-nowrap\"><i class=\"bi bi-star-fill"))));
    }

    @Test
    void 同型の他一覧の数値列も右寄せにそろえる_941() throws IOException {
        // 横扫: 見出しだけ左寄せだった画面（セルは既に右寄せ）と、両方左寄せだった画面
        assertNumericHeaders("templates/acceptance/list.html",
                List.of("acceptance.table.hours", "acceptance.table.amount"));
        assertNumericHeaders("templates/approval/inbox.html",
                List.of("approval.table.amount"));
        assertNumericHeaders("templates/approval/requests.html",
                List.of("approval.table.amount"));
        assertNumericHeaders("templates/ai/evaluation.html",
                List.of("ai.evaluation.col.adoption", "ai.evaluation.col.interview",
                        "ai.evaluation.col.win", "ai.evaluation.col.precision5",
                        "ai.evaluation.col.precision10", "ai.evaluation.col.latency",
                        "ai.evaluation.col.cost"));
        assertNumericHeaders("templates/candidate/list.html",
                List.of("candidate.desiredRate"));
        assertNumericHeaders("templates/contract/list.html",
                List.of("contract.table.price", "contract.priceRevision.selling",
                        "contract.priceRevision.cost"));
        assertNumericHeaders("templates/crm/kpi.html",
                List.of("crm.kpi.lead", "crm.kpi.converted", "crm.kpi.rate",
                        "crm.kpi.wonRate", "crm.kpi.count", "crm.kpi.amount",
                        "crm.kpi.weighted", "crm.kpi.stagnation", "crm.kpi.noActivity"));
        assertNumericHeaders("templates/engineer/detail.html",
                List.of("proposalHistory.unitPrice"));
        assertNumericHeaders("templates/privacy/holds.html",
                List.of("privacyHold.col.tenantRowCount"));
        assertNumericHeaders("templates/project/list.html",
                List.of("project.table.price", "project.table.required_count"));
        assertNumericHeaders("templates/analytics/staffing-heatmap.html",
                List.of("staffing.board.requiredCount",
                        "staffing.heatmap.drilldown.supplyFte"));
        assertNumericHeaders("templates/analytics/staffing-scenario-compare.html",
                List.of("staffing.timeline.percent"));

        assertJsNumericCells(Map.ofEntries(
                Map.entry("static/js/modules/candidate.js", List.of(
                        "<td class=\"text-end tabular-nums text-nowrap\">${c.desiredRate")),
                Map.entry("static/js/modules/contract.js", List.of(
                        "<td class=\"py-3 text-end tabular-nums text-nowrap\">")),
                Map.entry("static/js/modules/crm-kpi.js", List.of(
                        "<td class=\"text-end tabular-nums\">${s.count}</td>",
                        "<td class=\"text-end tabular-nums\">¥${Number(s.amount")),
                Map.entry("static/js/modules/project.js", List.of(
                        "<td class=\"font-monospace text-end tabular-nums text-nowrap\">${priceStr}</td>",
                        "<td class=\"text-end tabular-nums text-nowrap\">${proj.requiredCount")),
                Map.entry("static/js/modules/monthly-closing.js", List.of(
                        "numericCols = [4];", "numericCols = [2];",
                        "<td class=\"text-end tabular-nums text-nowrap\">¥${Number(r.billingAmount"))));
    }

    @Test
    void IDと番号とバージョンの列は左寄せのまま_941() throws IOException {
        // ID・番号・バージョン・ステータスコードは数値列ではないため右寄せにしない
        assertThat(thAttrs(read("templates/accounting/integration.html"),
                "accounting.table.id")).doesNotContain("text-end");
        assertThat(thAttrs(read("templates/accounting/integration.html"),
                "accounting.table.externalId")).doesNotContain("text-end");
        assertThat(thAttrs(read("templates/lifecycle/templates.html"),
                "lifecycle.templates.col.version")).doesNotContain("text-end");
        assertThat(thAttrs(read("templates/ai/evaluation.html"),
                "ai.evaluation.col.version")).doesNotContain("text-end");
        assertThat(read("templates/bp-company/list.html")).contains("<th>ID</th>");
        assertThat(read("templates/portal-admin/list.html")).contains("<th>ID</th>");
    }
}
