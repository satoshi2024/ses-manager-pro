package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1194: 権限の無い人に書くボタンが出て押すと必ず403になる9か所の回帰テスト。
 * サーバー側の403は維持し、画面側でボタンを出さない（sec:authorize / 権限マーカー）。
 */
class Issue1194WriteButtonPermissionTest {

    private static String read(String path) throws IOException {
        return Files.readString(Paths.get(path));
    }

    @Test
    void 要員スキル編集は管理者とHRだけに出る() throws IOException {
        String html = read("src/main/resources/templates/engineer/detail.html");
        assertTrue(html.contains("sec:authorize=\"hasAnyRole('管理者','HR')\"")
                && html.contains("onclick=\"openSkillModal()\""), "スキル編集ボタンの権限制御が無い");
        assertTrue(html.contains("id=\"skillEditModal\" tabindex=\"-1\" aria-hidden=\"true\" "
                + "sec:authorize=\"hasAnyRole('管理者','HR')\""), "スキル編集モーダルの権限制御が無い");
    }

    @Test
    void コンプライアンス保存は書けない人にボタンを出さずマネージャーは待遇方式を送らない() throws IOException {
        String js = read("src/main/resources/static/js/modules/contract-compliance.js");
        assertTrue(js.contains("$('#cd-save-btn').addClass('d-none')"), "保存ボタンを隠す処理が無い");
        assertTrue(js.contains("key === 'treatmentScheme' || key === 'agreementTargetFlag'"),
                "マネージャーが待遇方式を省略する処理が無い");
    }

    @Test
    void サーベイテンプレート作成は管理者とHRだけに出る() throws IOException {
        String html = read("src/main/resources/templates/surveys/index.html");
        assertTrue(html.contains("id=\"survey-write-permission\""), "survey書込みマーカーが無い");
        assertTrue(html.contains("data-bs-target=\"#templateModal\" sec:authorize=\"hasAnyRole('管理者','HR')\""),
                "テンプレート作成ボタンの権限制御が無い");
        String js = read("src/main/resources/static/js/modules/survey-management.js");
        assertTrue(js.contains("canWriteSurvey()"), "配信・催促・締切ボタンの権限制御が無い");
    }

    @Test
    void ポータル組織作成は管理者だけに出る() throws IOException {
        String html = read("src/main/resources/templates/portal-admin/list.html");
        assertTrue(html.contains("id=\"orgCreateButton\" sec:authorize=\"hasRole('管理者')\""),
                "組織作成ボタンの権限制御が無い");
    }

    @Test
    void ライセンスとアカウント参照登録は管理者とHRだけに出る() throws IOException {
        String html = read("src/main/resources/templates/asset/accounts.html");
        for (String id : new String[] {"btnOpenSystemModal", "btnOpenPlanModal", "btnOpenAccountModal"}) {
            assertTrue(html.contains("id=\"" + id + "\" sec:authorize=\"hasAnyRole('管理者','HR')\""),
                    id + " の権限制御が無い");
        }
        assertTrue(html.contains("id=\"asset-accounts-write-permission\""), "書込みマーカーが無い");
        String js = read("src/main/resources/static/js/modules/asset-accounts.js");
        assertTrue(js.contains("asset-accounts-write-permission"), "行ボタンの権限制御が無い");
    }

    @Test
    void 棚卸し画面は営業に案内だけ出しAPIを呼ばない() throws IOException {
        String html = read("src/main/resources/templates/asset/inventory.html");
        assertTrue(html.contains("id=\"asset-inventory-view-permission\""), "閲覧マーカーが無い");
        assertTrue(html.contains("sec:authorize=\"hasRole('営業')\"")
                && html.contains("#{asset.inventory.noPermission}"), "営業向け案内が無い");
        String js = read("src/main/resources/static/js/modules/asset-inventory.js");
        assertTrue(js.contains("asset-inventory-view-permission"), "API呼び出しの権限制御が無い");
    }

    @Test
    void ライフサイクルテンプレート無効化は管理者とHRだけに出る() throws IOException {
        String html = read("src/main/resources/templates/lifecycle/templates.html");
        assertTrue(html.contains("id=\"lifecycle-template-write-permission\""), "書込みマーカーが無い");
        String js = read("src/main/resources/static/js/modules/lifecycle.js");
        assertTrue(js.contains("canWriteTemplate"), "改定・無効化ボタンの権限制御が無い");
    }
}
