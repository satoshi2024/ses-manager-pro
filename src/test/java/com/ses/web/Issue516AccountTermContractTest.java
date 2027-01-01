package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #516（#426 の残り）: 利用者のアカウントを指す語は「アカウント」に揃え、銀行口座と紛らわしい「口座」を画面に出さない。
 * 「口座」を残してよいのは、BP の振込先（銀行口座）を指す文言だけ。
 */
class Issue516AccountTermContractTest {

    private static final List<String> BANK_ACCOUNT_KEY_PREFIXES = List.of(
            "portal.bp.", "error.portal.bp.", "portalAdmin.logs.guide", "error.accounting.bpBankAccountPending",
            // #531/#536 で追加した BP 振込先口座の表示名（銀行口座を指す）
            "approval.requestType.bp_bank_account.", "portalAdmin.logs.action.BANK_REQUEST",
            "portalAdmin.logs.targetType.BP_BANK_ACCOUNT",
            // #569/#571 で追加した BP 会社画面の振込先口座（銀行口座タブ・口座追加・口座種別/番号/名義の入力エラー）
            "bpCompany.bank.", "bpCompany.btn.addBank", "bpCompany.msg.bankRegistered",
            "bpCompany.tab.bank", "error.bpCompany.bankAccount.",
            // #667 で追加した承認対象の BP 振込先口座（銀行口座を指す）
            "approval.targetType.BP_BANK_ACCOUNT",
            // #823/#824 で追加した発行法人プロフィール・顧客別の振込先上書き（いずれも銀行口座を指す）
            "customer.accountHolderKanaOverride", "customer.accountNumberOverride",
            "customer.accountTypeOverride", "customer.bankOverride",
            "error.customer.validation.bankOverrideInvalid",
            "error.issuerProfile.accountNumberInvalid", "error.issuerProfile.multipleDefaultAccounts",
            "invoice.warning.bankAccountMissing", "invoice.warning.customerBankOverride",
            "issuerProfile.accountHolderKana", "issuerProfile.accountNumber",
            "issuerProfile.accountType", "issuerProfile.addAccount",
            "issuerProfile.bankAccounts", "issuerProfile.removeAccount",
            // 承認差分の振込先口座とBP振込先口座の承認・却下（いずれも銀行口座を指す）
            "approval.diffLabel.bankAccount", "bpCompany.msg.bankApproved",
            "bpCompany.msg.bankRejected",
            // #1753 で追加したBP会社の削除の確認（会社に付く銀行口座を指す）
            "bpCompany.delete.confirm",
            // 会計帳簿の普通預金補助簿・入金/支払元口座（いずれも銀行口座を指す）
            "gl.sub.bank", "error.gl.bankAccount.invalid",
            "invoice.payment.bankAccount", "invoice.bpTax.title",
            "invoice.bpTax.btn", "invoice.bpTax.bankAccount",
            "expense.field.paidBank",
            // #1573 で追加した銀行明細CSV取込・対応づけ・残高照合の銀行口座文言（いずれも銀行口座を指す）
            "gl.bank.", "error.gl.bank.",
            "error.reconciliation.accountSelectionRequired",
            "error.reconciliation.csvAccountRequired",
            "error.reconciliation.freeeWalletableIdRequired",
            // #1579 で追加したマスタ履歴の銀行口座の種別・項目（いずれも銀行口座を指す）
            "gl.history.typeIssuerBankAccount", "gl.history.typeBpBankAccount",
            "gl.historyField.accountType", "gl.historyField.accountNumber",
            "gl.historyField.accountHolder", "gl.historyField.defaultFlag",
            // #1612 で文言キーにした年度決算チェックの銀行照合の内訳（いずれも銀行口座を指す）
            "gl.yearEnd.checklist.detail.bank",
            // #1657 で内部値の表示名にした補助簿種別「銀行口座」と銀行明細の候補「口座間振替」
            // （いずれも銀行口座を指し、利用者のアカウントではない）
            "gl.label.subledgerType.BANK_ACCOUNT", "gl.label.sourceType.TRANSFER",
            // #1602 で追加した初期設定のチェックリストの振込先（銀行口座を指す）
            "dashboard.setup.bankAccount");

    @Test
    void 日本語の文言で口座を使うのは銀行口座の文言だけ() throws Exception {
        Properties messages = new Properties();
        try (Reader reader = new StringReader(
                new ClassPathResource("messages.properties").getContentAsString(StandardCharsets.UTF_8))) {
            messages.load(reader);
        }
        List<String> offending = messages.stringPropertyNames().stream()
                .filter(key -> messages.getProperty(key).contains("口座"))
                .filter(key -> BANK_ACCOUNT_KEY_PREFIXES.stream().noneMatch(key::startsWith))
                .sorted()
                .toList();
        assertThat(offending).isEmpty();
        assertThat(messages.getProperty("user.security.button")).isEqualTo("アカウントの安全");
        assertThat(messages.getProperty("activation.title")).isEqualTo("アカウントの設定");
        assertThat(messages.getProperty("securityNotice.accountChanged.title")).isEqualTo("あなたのアカウントが管理者に変更されました");
    }

    @Test
    void 利用者管理とログインと設定の画面の既定文言にも口座を残さない() throws Exception {
        for (String template : List.of("templates/user/list.html", "templates/login.html", "templates/activation/activate.html")) {
            String html = new ClassPathResource(template).getContentAsString(StandardCharsets.UTF_8);
            html = html.replaceAll("(?s)<!--.*?-->", "");
            assertThat(html).as(template).doesNotContain("口座");
        }
    }
}
