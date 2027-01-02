package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1234 入力途中破棄の注意（共通部品）と、#1235 日本語残り
 * （システム設定の派遣の説明・事業報告の労使協定の注意・契約詳細の根拠）の契約。
 */
class Issue1234UnsavedGuardAnd1235I18nTest {

    @Test
    void unsavedGuardCoversEscBackdropDismissAndBeforeUnload() throws Exception {
        String js = read("static/js/common.js");
        assertTrue(js.contains("SES.unsavedGuard"), "共通部品で一括して守る");
        assertTrue(js.contains("shown.bs.modal") && js.contains("isDirty"),
                "開いた時点の写しと比べて入力途中か判定する");
        assertTrue(js.contains("e.key !== 'Escape'"), "Escを横取りする");
        assertTrue(js.contains("[data-bs-dismiss=\"modal\"]"), "閉じるボタンを横取りする");
        assertTrue(js.contains("beforeunload"), "読み直し・戻るでも注意する");
        assertTrue(js.contains("common.unsaved.text"), "注意文は翻訳キーで出す");
        assertTrue(js.contains("data-no-unsaved-guard"), "除外の逃げ道がある");
        assertTrue(js.contains("globalSearchModal"), "横断検索は対象外");
        // 自review P2: 表示開始時点で基準を取り、合成確定（ピッカー・候補選択）も触った扱いにする。
        assertTrue(js.contains("show.bs.modal") && js.contains("markTouched"),
                "show時点で基準を取り、合成確定を受け付ける");
        assertTrue(read("static/js/date-picker.js").contains("SES.unsavedGuard.markTouched(input)"),
                "日付ピッカー確定がmarkTouchedを呼ぶ");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = load(bundle);
            for (String key : new String[]{"common.unsaved.title", "common.unsaved.text",
                    "common.unsaved.discard", "common.unsaved.stay"}) {
                assertTrue(props.getProperty(key) != null && !props.getProperty(key).isBlank(),
                        bundle + " " + key);
            }
        }
    }

    @Test
    void dispatchConfigDescriptionsAreTranslatedWithoutDevNumbersOrColumnNames() throws Exception {
        String js = read("static/js/modules/system-config.js");
        assertTrue(js.contains("'systemConfig.desc.' + key"));
        // 日本語でも翻訳を優先する（DB説明の開発番号・列名を出さない）。
        assertFalse(js.contains("lang.indexOf('ja')"), "日本語だけDB説明を出す分岐を残さない");
        String[] keys = {
                "systemConfig.desc.health.doctor-interview.implement-months",
                "systemConfig.desc.health.doctor-interview.opinion-months",
                "systemConfig.desc.health.stress-check.small-workplace-mandatory-from",
                "systemConfig.desc.health.stress-check.reminder-limit",
                "systemConfig.desc.compliance.template.DISPATCH_LEDGER.version",
                "systemConfig.desc.compliance.template.DISPATCH_NOTICE.version",
                "systemConfig.desc.compliance.template.EMPLOYMENT_CONDITIONS_STATEMENT.version",
                "systemConfig.desc.compliance.template.INDIVIDUAL_CONTRACT.version",
                "systemConfig.desc.dispatch.margin.fee-tax-included",
                "systemConfig.desc.dispatch.margin.fee-tax-rate-percent",
                "systemConfig.desc.dispatch.margin.deadline-months",
                "systemConfig.desc.company.phone",
                "systemConfig.desc.attendance.sync.timezone",
                "systemConfig.desc.attendance.submission-closing-day",
                "systemConfig.desc.attendance.discrepancy.threshold-minutes"};
        Properties ja = load("messages.properties");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = load(bundle);
            for (String key : keys) {
                String value = props.getProperty(key);
                assertTrue(value != null && !value.isBlank(), bundle + " " + key);
                assertFalse(value.contains("#1023") || value.contains("#1024")
                        || value.contains("billing_amount"), bundle + " " + key + ": " + value);
                if (!bundle.equals("messages.properties")) {
                    assertFalse(value.equals(ja.getProperty(key)), bundle + " " + key + " が日本語のコピー");
                    assertFalse(value.matches(".*[\\u3040-\\u30ff].*"),
                            bundle + " " + key + " にかなが残っている: " + value);
                }
            }
        }
    }

    @Test
    void annualReportAgreementNoteAndContractBasisUseScreenLanguage() throws Exception {
        String report = read("static/js/modules/dispatch-report.js");
        assertTrue(report.contains("dispatchReport.agreement.valid")
                && report.contains("dispatchReport.agreement.none"));
        assertFalse(report.contains("esc(summary.agreementAttachmentNote)"),
                "サーバの日本語文をそのまま出さない");

        String contract = read("static/js/modules/contract-compliance.js");
        assertTrue(contract.contains("cpp.limitation.exemptionBasis.indefinite")
                && contract.contains("cpp.limitation.exemptionBasis.age60"));
        assertTrue(contract.contains("cpp.limitation.exemptionLabel."));

        for (String bundle : new String[]{"messages_en.properties", "messages_ko.properties",
                "messages_zh_CN.properties"}) {
            Properties props = load(bundle);
            for (String key : new String[]{"dispatchReport.agreement.valid",
                    "dispatchReport.agreement.none", "dispatchReport.agreement.attach",
                    "cpp.limitation.exemptionBasis.indefinite",
                    "cpp.limitation.exemptionBasis.age60",
                    "error.ingestion.textExtractionFailed", "error.ingestion.internalError",
                    "error.ingestion.parseFailedManual"}) {
                String value = props.getProperty(key);
                assertTrue(value != null && !value.isBlank(), bundle + " " + key);
                assertFalse(value.matches(".*[\\u3040-\\u30ff].*"),
                        bundle + " " + key + " にかなが残っている: " + value);
            }
        }
    }

    private static Properties load(String path) throws Exception {
        Properties props = new Properties();
        try (var reader = new InputStreamReader(
                new ClassPathResource(path).getInputStream(), StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        return props;
    }

    private static String read(String path) throws Exception {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }
}
