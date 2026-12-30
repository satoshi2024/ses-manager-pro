package com.ses.service.gl.eltax;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Java側で連結して組み立てる文言キー（#1580）の値域台帳。
 *
 * <p>{@code MessageBundleConsistencyTest} は4言語のキー集合がそろっていることしか見ないため、
 * 連結キーを4言語とも消すと素通りし、画面・PDFにキー名そのものが出る
 * （{@code use-code-as-default-message}）。ここに値域を全部書き、4言語すべてに
 * 空でない値があることを固定する。新しいコードを足したら、この台帳にも足すこと。
 * change / reason / issue / note の4族は、バンドル側に台帳に無いキーが増えた場合も
 * 落とす（台帳の更新漏れ検出）。PDF見出し（{@code gl.eltax.localTax.*}）は画面用キーと
 * 同じ接頭辞を共有するため、台帳からバンドルへの向きだけを見る。</p>
 */
class GlEltaxDynamicMessageKeysTest {

    private static final List<String> BUNDLES = List.of(
            "messages.properties", "messages_en.properties",
            "messages_zh_CN.properties", "messages_ko.properties");

    /** 族ごとの値域。キーは接頭辞＋コードで組み立てる。 */
    private static final Map<String, List<String>> LEDGER = new LinkedHashMap<>();

    static {
        // GlEltaxAssetService.row() の reasonCode（gl.eltax.asset.change.<code>）
        LEDGER.put("gl.eltax.asset.change.", List.of(
                "FIRST_YEAR", "NEW", "MOVED_IN", "MOVED_OUT", "CHANGED",
                "DISPOSED_SALE", "DISPOSED_RETIREMENT", "REMOVED_OTHER"));
        // GlEltaxAssetService.decision() の reasonCode（gl.eltax.asset.reason.<code>）
        LEDGER.put("gl.eltax.asset.reason.", List.of(
                "OVERRIDE", "INTANGIBLE", "DEFERRED", "LUMP_SUM_3Y",
                "EXPENSE", "VEHICLE", "SME_IMMEDIATE", "NORMAL"));
        // GlEltaxAssetService の Issue code（gl.eltax.asset.issue.<code>）
        LEDGER.put("gl.eltax.asset.issue.", List.of(
                "VEHICLE_CONFIRM", "DISPOSAL_DATE_MISSING", "SME_RANGE", "TREATMENT_RANGE",
                "SUBMISSION_MISSING", "OWNER_INVALID", "OWNER_MISMATCH",
                "ASSET_CODE_INVALID", "NAME_MISSING", "NAME_TOO_LONG", "NAME_CHAR",
                "QUANTITY_INVALID", "TYPE_MISSING",
                "ACQUISITION_DATE_MISSING", "ACQUISITION_AFTER_JAN1", "ACQUISITION_DATE_INVALID",
                "COST_INVALID", "COST_NOT_INTEGER", "COST_TOO_LONG",
                "USEFUL_LIFE_INVALID", "CHANGE_REASON_INVALID"));
        // GlEltaxLocalTaxService.note() の key（gl.eltax.note.<key>）
        LEDGER.put("gl.eltax.note.", List.of(
                "companyNameMissing", "companyNameFromOrganization",
                "corporateNumberFromRegistration", "corporateNumberMissing",
                "capitalMissing", "capitalEtcDefinition", "employeeDefinition",
                "officeMonthsAssumed", "officeAddressMissing", "officeMissing",
                "monthsDefinition", "incomeAndTaxBlank",
                "branchOfficeNotRegistrable", "capitalComponentMissing",
                "employeeUnknownIncluded"));
        // GlEltaxLocalTaxPdf.label() の key（gl.eltax.localTax.<key>）
        LEDGER.put("gl.eltax.localTax.", List.of(
                "title", "subtitle", "companyName", "corporateNumber", "period", "months",
                "capital", "capitalEtc", "employeeCount", "incomeAmount", "taxAmount",
                "offices", "officeName", "officeAddress", "officeMonths"));
    }

    /** バンドル側の余分なキーも台帳漏れとして落とす族（接頭辞をこの族だけが使うもの）。 */
    private static final Set<String> EXACT_FAMILIES = Set.of(
            "gl.eltax.asset.change.", "gl.eltax.asset.reason.",
            "gl.eltax.asset.issue.", "gl.eltax.note.");

    @Test
    void 連結キーの値域が4言語すべてにある() throws Exception {
        for (String bundle : BUNDLES) {
            Properties properties = PropertiesLoaderUtils.loadProperties(new ClassPathResource(bundle));
            Set<String> defined = properties.stringPropertyNames();
            for (Map.Entry<String, List<String>> family : LEDGER.entrySet()) {
                String prefix = family.getKey();
                Set<String> expected = new TreeSet<>();
                family.getValue().forEach(code -> expected.add(prefix + code));

                Set<String> missing = new TreeSet<>(expected);
                missing.removeAll(defined);
                assertThat(missing)
                        .as("%s に連結キーの文言がありません（4言語とも消すと画面にキー名が出ます）", bundle)
                        .isEmpty();
                for (String key : expected) {
                    assertThat(properties.getProperty(key))
                            .as("%s の %s が空です", bundle, key)
                            .isNotBlank();
                }
                if (EXACT_FAMILIES.contains(prefix)) {
                    Set<String> unlisted = new TreeSet<>();
                    defined.stream().filter(k -> k.startsWith(prefix)).forEach(unlisted::add);
                    unlisted.removeAll(expected);
                    assertThat(unlisted)
                            .as("%s の %s* に台帳に無いキーがあります。新しいコードなら台帳へ足してください",
                                    bundle, prefix)
                            .isEmpty();
                }
            }
        }
    }
}
