package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #1534 の画面契約テスト:
 * - 文書詳細の保存期限表示（RESIGNATION_DATE / CLOSED_AT / DISPATCH_END × 確定済み・下書き・日付あり）。
 * - 自分の健康の取扱い方針欄（未登録でも表示、PDF なしならリンクなし、幅 375px で折り返し）。
 */
class Issue1534UiContractTest {

    @Test
    void 文書詳細の保存期限は確定済みで起算ルールと年数を出し廃棄可否は変えない() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/document.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("function retentionUntilText(doc)")
                .contains("$('#detailRetentionUntil').text(retentionUntilText(doc));")
                .contains("document.detail.retentionPendingResignation")
                .contains("document.detail.retentionPendingContractEnd")
                .contains("document.detail.retentionPendingDispatchEnd")
                .contains("doc.status === 'DISPOSED' || !doc.retentionUntil || doc.retentionUntil > today");

        // Node.js があれば実際の関数を実行して全組み合わせを確かめる
        Process probe = new ProcessBuilder("node", "-v").start();
        assumeTrue(probe.waitFor() == 0, "node is required");

        int start = js.indexOf("function retentionUntilText(doc)");
        int end = js.indexOf("function renderDetail(doc)");
        String fn = js.substring(start, end);
        String script = """
                const SES = {
                  i18n: {
                    t: (key, args) => {
                      const map = {
                        'document.detail.retentionPendingResignation': '退職日から {0} 年（退職日が入ると自動で決まります）',
                        'document.detail.retentionPendingContractEnd': '契約終了日から {0} 年（契約終了日が入ると自動で決まります）',
                        'document.detail.retentionPendingDispatchEnd': '派遣の終了日から {0} 年（派遣が終わった後に、もう一度交付または確定して保管すると決まります。派遣元管理台帳は、継続する派遣や教育訓練・相談の記録がある場合の労働契約の終了も待ちます）',
                        'document.detail.retentionUndecided': '未確定 (確定後に自動算出)'
                      };
                      let m = map[key] || key;
                      if (Array.isArray(args)) args.forEach((a, i) => { m = m.replace('{' + i + '}', String(a)); });
                      return m;
                    }
                  }
                };
                """ + fn + """
                const cases = [
                  [{ status: 'CONFIRMED', retentionStartRule: 'RESIGNATION_DATE', retentionYears: 5 }, '退職日から 5 年（退職日が入ると自動で決まります）'],
                  [{ status: 'AMENDED', retentionStartRule: 'RESIGNATION_DATE', retentionYears: 5 }, '退職日から 5 年（退職日が入ると自動で決まります）'],
                  [{ status: 'DRAFT', retentionStartRule: 'RESIGNATION_DATE', retentionYears: 5 }, '未確定 (確定後に自動算出)'],
                  [{ status: 'CONFIRMED', retentionStartRule: 'RESIGNATION_DATE', retentionYears: 5, retentionUntil: '2031-03-31' }, '2031-03-31'],
                  [{ status: 'CONFIRMED', retentionStartRule: 'CLOSED_AT', retentionYears: 10 }, '契約終了日から 10 年（契約終了日が入ると自動で決まります）'],
                  [{ status: 'DRAFT', retentionStartRule: 'CLOSED_AT', retentionYears: 10 }, '未確定 (確定後に自動算出)'],
                  [{ status: 'CONFIRMED', retentionStartRule: 'DISPATCH_END', retentionYears: 3 }, '派遣の終了日から 3 年（派遣が終わった後に、もう一度交付または確定して保管すると決まります。派遣元管理台帳は、継続する派遣や教育訓練・相談の記録がある場合の労働契約の終了も待ちます）'],
                  [{ status: 'AMENDED', retentionStartRule: 'DISPATCH_END', retentionYears: 3 }, '派遣の終了日から 3 年（派遣が終わった後に、もう一度交付または確定して保管すると決まります。派遣元管理台帳は、継続する派遣や教育訓練・相談の記録がある場合の労働契約の終了も待ちます）'],
                  [{ status: 'DRAFT', retentionStartRule: 'DISPATCH_END', retentionYears: 3 }, '未確定 (確定後に自動算出)'],
                  [{ status: 'CONFIRMED', retentionStartRule: 'DISPATCH_END', retentionYears: 3, retentionUntil: '2030-03-31' }, '2030-03-31'],
                  [{ status: 'CONFIRMED', retentionStartRule: 'TRANSACTION_DATE', retentionYears: 7 }, '未確定 (確定後に自動算出)'],
                  [{ status: 'DRAFT', retentionStartRule: 'TRANSACTION_DATE', retentionYears: 7 }, '未確定 (確定後に自動算出)']
                ];
                for (const [doc, expected] of cases) {
                  const actual = retentionUntilText(doc);
                  if (actual !== expected) {
                    console.error(JSON.stringify({ doc, expected, actual }));
                    process.exit(1);
                  }
                }
                console.log('OK');
                """;
        Process run = new ProcessBuilder("node", "-e", script).redirectErrorStream(true).start();
        String out = new String(run.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, run.waitFor(), out);
        assertEquals("OK", out);
    }

    @Test
    void 自分の健康画面は未登録でも有効な方針を出し番号なしURLでPDFを開き375pxでも折り返す() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/health-profile.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("data.effectivePolicy")
                .contains("/api/profile/health/policy/download")
                .contains("policy.versionLabel")
                .contains("policy.effectiveFrom")
                .contains("policy.notifiedOn")
                .contains("policy.hasDocument")
                .contains("col-12 col-sm-4")
                .contains("col-12 col-sm-8")
                .contains("text-break")
                .contains("policyCard + card(t('health.profile.title')")
                .contains("policyCard + groupCard")
                .doesNotContain("/api/health-workers/policies/");
    }
}
