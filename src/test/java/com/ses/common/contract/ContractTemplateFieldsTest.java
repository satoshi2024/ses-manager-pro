package com.ses.common.contract;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** 契約書テンプレート差し込み項目カタログの検証（#829）。 */
class ContractTemplateFieldsTest {

    @Test
    void 顧客向けで支払単価を使うと禁止項目になる() {
        assertThat(ContractTemplateFields.forbiddenKeys("CUSTOMER", "<p>{{costPrice}}</p>"))
                .containsExactly("costPrice");
        // snake_case 記法でもすり抜けない
        assertThat(ContractTemplateFields.forbiddenKeys("CUSTOMER", "<p>{{cost_price}}</p>"))
                .containsExactly("costPrice");
        assertThat(ContractTemplateFields.forbiddenKeys(null, "<p>{costPrice}</p>"))
                .containsExactly("costPrice");
    }

    @Test
    void BP向けで売単価を使うと禁止項目になり支払単価は使える() {
        assertThat(ContractTemplateFields.forbiddenKeys("BP", "<p>{{sellingPrice}}</p>"))
                .containsExactly("sellingPrice");
        assertThat(ContractTemplateFields.forbiddenKeys("BP", "<p>{{costPrice}}</p>")).isEmpty();
        assertThat(ContractTemplateFields.forbiddenKeys("CUSTOMER", "<p>{{sellingPrice}}</p>")).isEmpty();
    }

    @Test
    void 超過控除単価は両種別で使える() {
        String html = "<p>{{overUnitPrice}} {{deductionUnitPrice}}</p>";
        assertThat(ContractTemplateFields.forbiddenKeys("CUSTOMER", html)).isEmpty();
        assertThat(ContractTemplateFields.forbiddenKeys("BP", html)).isEmpty();
    }

    @Test
    void 未知の二重波括弧項目を検出する() {
        assertThat(ContractTemplateFields.unknownDoubleBraceKeys("<p>{{workLocaton}}</p>"))
                .containsExactly("workLocaton");
        assertThat(ContractTemplateFields.unknownDoubleBraceKeys("<p>{{workLocation}}</p>")).isEmpty();
        // 一重波括弧の無関係な語は未知扱いしない（CSS等を壊さない）
        assertThat(ContractTemplateFields.unknownDoubleBraceKeys("<style>.a{color}</style>")).isEmpty();
    }

    @Test
    void 使用項目はカタログ順で重複なく返る() {
        assertThat(ContractTemplateFields.usedKeys(
                "<p>{{workLocation}} {{contractNo}} {{workLocation}} {sellingPrice}</p>"))
                .containsExactly("contractNo", "workLocation", "sellingPrice");
        assertThat(ContractTemplateFields.allowedFieldsJson("<p>{{contractNo}}</p>"))
                .isEqualTo("[\"contractNo\"]");
    }

    @Test
    void 種別と用紙の正規化() {
        assertThat(ContractTemplateFields.normalizeAudience(null)).isEqualTo("CUSTOMER");
        assertThat(ContractTemplateFields.normalizeAudience("bp")).isEqualTo("BP");
        assertThat(ContractTemplateFields.normalizeAudience("OTHER")).isNull();
        assertThat(ContractTemplateFields.normalizePaperSize(null)).isEqualTo("A4");
        assertThat(ContractTemplateFields.normalizePaperSize("b5")).isEqualTo("B5");
        assertThat(ContractTemplateFields.normalizePaperSize("A3")).isNull();
    }

    @Test
    void 種別ごとの項目一覧は相手方単価を含まない() {
        List<String> customerKeys = ContractTemplateFields.allowedFor("CUSTOMER").stream()
                .map(ContractTemplateFields.Field::key).toList();
        List<String> bpKeys = ContractTemplateFields.allowedFor("BP").stream()
                .map(ContractTemplateFields.Field::key).toList();
        assertThat(customerKeys).contains("sellingPrice").doesNotContain("costPrice");
        assertThat(bpKeys).contains("costPrice").doesNotContain("sellingPrice");
    }

    @Test
    void ひな形migrationのallowed_fields_jsonは本文の使用項目と一致する() throws Exception {
        String sql = Files.readString(Path.of(
                "src/main/resources/db/migration/V234__contract_template_audience_and_forms.sql"));
        // ひな形3件が法務確認の明記付き・無効（active_flag=0）で入っていること。
        // 法務確認後に管理者が有効化するまで選択肢に出ない。
        assertThat(sql).contains("個別契約書（準委任・顧客向け）（ひな形・要法務確認）")
                .contains("個別契約書（準委任・BP向け）（ひな形・要法務確認）")
                .contains("業務委託基本契約書（準委任）（ひな形・要法務確認）");
        int count = 0;
        for (String chunk : sql.split("INSERT INTO m_contract_template")) {
            Matcher tail = Pattern.compile(
                    "', 1, 0, '(CUSTOMER|BP)', 'A4', '(\\[[^']*\\])'\\);").matcher(chunk);
            if (!tail.find()) {
                continue;
            }
            count++;
            String audience = tail.group(1);
            String allowedJson = tail.group(2);
            assertThat(ContractTemplateFields.allowedFieldsJson(chunk)).isEqualTo(allowedJson);
            assertThat(ContractTemplateFields.forbiddenKeys(audience, chunk)).isEmpty();
            assertThat(ContractTemplateFields.unknownDoubleBraceKeys(chunk)).isEmpty();
        }
        assertThat(count).isEqualTo(3);
    }

    @Test
    void BP向けひな形は明示事項をすべて含む() throws Exception {
        String sql = Files.readString(Path.of(
                "src/main/resources/db/migration/V234__contract_template_audience_and_forms.sql"));
        // 明示事項: 業務内容・報酬額・支払期日・支払方法・検査完了期日・作業期間・契約日・作業場所
        for (String key : List.of("jobDescription", "costPrice", "paymentDueDate", "paymentMethod",
                "inspectionDueDate", "workPeriod", "contractDate", "workLocation")) {
            assertThat(sql).contains("{{" + key + "}}");
        }
    }
}
