package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1192（要員未紐付けの共通案内）・#1193（自分の無効化確認とボタン無効化）・
 * #1195（組織作成の会社名選択）の画面契約。
 */
class Issue1192To1195PortalUserContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    @Test
    void 未紐付けは共通案内で入力を止める() throws Exception {
        String common = read("src/main/resources/static/js/common.js");
        assertTrue(common.contains("myNotLinked"), "共通案内があること");
        assertTrue(common.contains("my.notLinked.guide"), "案内文言キーを使うこと");
        assertTrue(common.contains("/api/my/session-context"), "/my 画面で紐付けを確認すること");
        assertTrue(common.contains("el.disabled = true"), "入力欄・ボタンを無効化すること");
        assertTrue(common.contains("notLinked = true"), "画面側が未紐付けと判定できること");

        // 生fetchの画面も共通案内へ寄せ、短い文言だけにしない
        for (String module : new String[]{"attendance-my.js", "leave-my.js", "my-payroll.js"}) {
            String js = read("src/main/resources/static/js/modules/" + module);
            assertTrue(js.contains("SES.myNotLinked"), module + " が共通案内を使うこと");
        }
    }

    @Test
    void 自分の行は無効化削除できず無効化には確認がある() throws Exception {
        String js = read("src/main/resources/static/js/modules/user.js");
        assertTrue(js.contains("user.selfAccount"), "本人の行を判定すること");
        assertTrue(js.contains("error.user.selfDisable"), "無効化できない理由を出すこと");
        assertTrue(js.contains("error.user.selfDelete"), "削除できない理由を出すこと");
        assertTrue(js.contains("user.confirm.disableTitle"), "無効化に確認ダイアログがあること");
        assertTrue(js.contains("toggleUserStatusConfirmed"), "確認後にだけ無効化すること");
    }

    @Test
    void 組織作成は会社名で選んで確定前に会社名を出す() throws Exception {
        String template = read("src/main/resources/templates/portal-admin/list.html");
        assertFalse(template.contains("id=\"orgCreateTarget\" min=\"1\""),
                "番号入力に戻さないこと");
        assertTrue(template.contains("orgCreateSelected"), "選択した会社名の表示欄があること");
        assertTrue(template.contains("id=\"orgCreateConfirmButton\" disabled"),
                "会社を選ぶまで確定できないこと");

        String js = read("src/main/resources/static/js/modules/portal-admin.js");
        assertTrue(js.contains("/api/autocomplete/customer-options"), "顧客を名前候補で選ぶこと");
        assertTrue(js.contains("/api/bp-companies/autocomplete"), "BP会社を名前候補で選ぶこと");
        assertTrue(js.contains("SES.autocomplete.attach"), "既存のサジェスト方式を使うこと");
        assertTrue(js.contains("portalAdmin.orgs.selectedCompany"), "確定前に会社名を出すこと");
        assertFalse(js.contains("Number(target)"), "入力した番号をそのまま送らないこと");
    }
}
