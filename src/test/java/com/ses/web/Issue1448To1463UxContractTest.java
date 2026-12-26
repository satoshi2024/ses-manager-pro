package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 結合テストR6 の画面の改善16件（#1448〜#1463）の回帰。 */
class Issue1448To1463UxContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of("src/main/resources", path), StandardCharsets.UTF_8);
    }

    private static String module(String name) throws Exception {
        return read("static/js/modules/" + name + ".js");
    }

    @Test
    void 面談の欄に名前があり幅が足りる() throws Exception {
        assertThat(module("my-interviews")).contains("small text-nowrap", "text-break");
        // #1449・#1451
        assertThat(module("interview")).contains("text-nowrap iv-participant-remove",
                "aria-label=\"${esc(typeName)}\"", "aria-label=\"${esc(personName)}\"",
                "aria-label=\"${esc(emailName)}\"");
        assertThat(module("one-on-one-management")).contains("for=\"schedule-date\"",
                "for=\"schedule-duration\"", "for=\"schedule-location\"", "for=\"schedule-url\"",
                "for=\"done-note\"", "for=\"private-note\"");
    }

    @Test
    void 読み込みの失敗は画面に残りもう一度を押せる() throws Exception {
        // #1453〜#1455
        assertThat(module("labor-condition")).contains("LaborConditionCard.reload()", "common.listLoadFailed");
        for (String name : List.of("proposal-kanban", "health", "health-profile",
                "one-on-one-management", "user-permission-groups")) {
            assertThat(module(name)).as(name).contains("SES.listLoadError.show(");
        }
        assertThat(read("templates/health/list.html")).contains("#{common.loading}");
        assertThat(read("templates/health/profile.html")).contains("#{common.loading}");
    }

    @Test
    void 期限を過ぎた行に明るい固定色を使わない() throws Exception {
        assertThat(module("labor-contract-deadlines")).contains("labor-deadline-overdue")
                .doesNotContain("table-danger");
        assertThat(read("static/css/common.css")).contains("tr.labor-deadline-overdue");
    }

    @Test
    void 健康の必須欄は印と検査があり黙って戻らない() throws Exception {
        String health = module("health");
        for (String id : List.of("wpName", "polVersion", "polDecided", "planYear", "rpYear",
                "rdYear", "gaName", "gaCount", "rpSubmitted")) {
            assertThat(health).as(id).contains("required(field('" + id + "'");
        }
        assertThat(health).contains("required(selectField('rpWorkplaceId'", "required(selectField('rdWorkplaceId'",
                        "health.requiredMissing", "health.document.choose", "health.retention.range")
                .doesNotContain("if (!file) { return; }", "if (!val('rpSubmitted')) { return; }");
    }

    @Test
    void 確認にブラウザ標準の窓を使わない() throws Exception {
        // #1457
        assertThat(read("static/js/common.js")).contains("confirmCancelFuture");
        for (String name : List.of("proposal-kanban", "candidate", "engineer-account-link", "quotation")) {
            assertThat(module(name)).as(name).doesNotContainPattern("(?<![\\w.])(window\\.)?(alert|confirm)\\(");
        }
    }

    @Test
    void 開いている画面の区分がサイドバーで開く() throws Exception {
        // #1458: 開閉の表示（aria-expanded と show）の両方。
        String sidebar = read("templates/layout/sidebar.html");
        for (String key : List.of("currentNavKey == '/interview'",
                "currentNavKey == '/labor-contract-deadlines'",
                "currentNavKey == '/my/treatment-statements'",
                "#strings.startsWith(currentNavKey, '/health')")) {
            assertThat(sidebar.split(java.util.regex.Pattern.quote(key), -1).length - 1)
                    .as(key).isGreaterThanOrEqualTo(2);
        }
    }

    @Test
    void 人の列は氏名でストレスチェックの日は受検日() throws Exception {
        String health = module("health");
        assertThat(health).contains("health.field.stressTakenDate", "health.stress.roundTitle",
                        "health.plan.heading", "health.filter.heading")
                .doesNotContain("table(['ID', t('health.field.name')");
        assertThat(read("messages.properties")).contains("health.workplace.title=事業場\n");
    }

    @Test
    void 日時の欄は空白で見せて値はTのまま() throws Exception {
        assertThat(read("static/js/date-picker.js")).contains("'datetime-local': 'yyyy-MM-dd HH:mm'",
                "showDatetimeWithSpace(input)", "'$1T$2'", "'$1 $2'");
    }

    @Test
    void 健康の詳細は入力途中で離れる前に聞く() throws Exception {
        // #1463: 一覧の編集・札・絞り込み・保存以外の操作の全部が確認を通る。
        assertThat(module("health")).contains("common.unsaved.leaveText", "#healthTabs a", "beforeunload",
                "guardDetail(function () { loadCheckupDetail(", "guardDetail(function () { loadInterviewDetail(",
                "guardDetail(function () { loadStressDetail(", "guardDetail(function () { editWorker(");
    }
}
