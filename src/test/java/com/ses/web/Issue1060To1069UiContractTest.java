package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 結合テストR5 #1060〜#1069 の画面側回帰テスト。
 * APIはあるのに画面から呼べない／画面の部品が取り込まれない類の欠落を固定する。
 */
class Issue1060To1069UiContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    void dispatchRecords_contractModeSuppressesCommonToast() throws Exception {
        // #1060: 準委任の詳細を開くだけで派遣でない旨のエラートーストを出さない
        String js = read("static/js/modules/dispatch-records.js");
        assertThat(js).contains("sesErrorHandledByScreen: mode === 'contract'");
    }

    @Test
    void dispatchManagement_marginModalsInsideContentFragment() throws Exception {
        // #1061: モーダルが layout:fragment="content" の外にあると画面に取り込まれない
        String html = read("templates/dispatch-management/list.html");
        int contentStart = html.indexOf("layout:fragment=\"content\"");
        int wageModal = html.indexOf("id=\"dispatchMarginWageModal\"");
        int publicationModal = html.indexOf("id=\"dispatchMarginPublicationModal\"");
        int pageJs = html.indexOf("layout:fragment=\"page-js\"");
        assertThat(contentStart).isGreaterThanOrEqualTo(0);
        assertThat(wageModal).isGreaterThan(contentStart).isLessThan(pageJs);
        assertThat(publicationModal).isGreaterThan(contentStart).isLessThan(pageJs);
        // 初期化がモーダル欠落で止まらない防御も固定する
        String js = read("static/js/modules/dispatch-margin.js");
        assertThat(js).contains("wageModalEl ? new bootstrap.Modal(wageModalEl) : null");
    }

    @Test
    void leaveManagement_hasGrantFormCallingGrantApi() throws Exception {
        // #1065: 休暇の付与を画面から登録できる
        String html = read("templates/leave/management.html");
        assertThat(html).contains("id=\"leaveGrantEngineer\"")
                .contains("id=\"leaveGrantDays\"")
                .contains("id=\"leaveGrantDate\"")
                .contains("id=\"leaveGrantSubmit\"");
        String js = read("static/js/modules/leave-management.js");
        assertThat(js).contains("fetch('/api/leave/ledger/grants'");
    }

    @Test
    void engineerList_hasSkillTagManagementAndBirthFields() throws Exception {
        // #1066: スキルマスタの登録・変更・削除を画面から行える
        String html = read("templates/engineer/list.html");
        assertThat(html).contains("id=\"skillTagModal\"")
                .contains("openSkillTagModal()")
                // #1067: 生年月日・性別・国籍を要員の登録・編集で入れる
                // #1119: 生年月日・性別の欄は管理者・HRだけに出す
                .contains("id=\"eng-birthDate\"")
                .contains("id=\"eng-gender\"")
                .contains("id=\"eng-nationality\"")
                .contains("currentRoleCode == '管理者' or currentRoleCode == 'HR'");
        String js = read("static/js/modules/engineer.js");
        assertThat(js).contains("url: id ? '/api/skill-tags/' + id : '/api/skill-tags'")
                .contains("method: 'DELETE'")
                // #1119: 欄が無いロールは生年月日・性別を送らない（空のnullで既存値を消さない）
                .contains("data.birthDate = $('#eng-birthDate').val()")
                .contains("data.gender = $('#eng-gender').val()")
                .contains("$('#eng-birthDate').val(eng.birthDate");
    }

    @Test
    void customerList_hasAddressAndKanaFields() throws Exception {
        // #1068: 顧客の住所・会社名カナを登録・編集で入れる
        String html = read("templates/customer/list.html");
        assertThat(html).contains("id=\"cust-address\"").contains("id=\"cust-companyNameKana\"");
        String js = read("static/js/modules/customer.js");
        assertThat(js).contains("address: $('#cust-address').val()")
                .contains("companyNameKana: $('#cust-companyNameKana').val()")
                .contains("$('#cust-address').val(cust.address");
    }

    @Test
    void bpCompany_bankAccountApprovalAndAddFields() throws Exception {
        // #1069: 承認待ち口座を一覧で承認・却下でき、追加時に種別・有効期間を選べる
        String js = read("static/js/modules/bp-company.js");
        assertThat(js).contains("decideBankAccount(${b.id}, true)")
                .contains("decideBankAccount(${b.id}, false)")
                .contains("/bank-accounts/${accountId}/approval")
                .contains("id=\"swalAccountType\"")
                .contains("id=\"swalValidFrom\"")
                .contains("id=\"swalValidTo\"");
    }

    private static String read(String relative) throws Exception {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }
}
