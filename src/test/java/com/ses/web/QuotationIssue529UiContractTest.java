package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #529 受注・失注済みの見積は閲覧専用の詳細が開くため、一覧のボタン名を「詳細」にすることの回帰テスト。 */
class QuotationIssue529UiContractTest {

    @Test
    void 受注と失注の行のボタンは承認待ちと同じく詳細と表示する() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/quotation.js"), StandardCharsets.UTF_8);
        assertThat(js).contains(
                "const readOnlyRow = approvalPending || q.status === '受注' || q.status === '失注';",
                "readOnlyRow ? SES.i18n.t('common.detail', '詳細') : SES.i18n.t('common.btn.edit', '編集')");
        // モーダル側の閲覧専用判定（受注・失注）と一覧の判定がずれないこと
        assertThat(js).contains("const isTerminal = q && (q.status === '受注' || q.status === '失注');");
    }
}
