package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #830: 編集画面の入力欄と出力時選択（年齢・性別・最寄駅）の配線。 */
class SkillSheet830UiContractTest {

    private String read(String path) throws Exception {
        return Files.readString(Path.of(path));
    }

    @Test
    void 要員編集に職務要約と自己PRの入力がある() throws Exception {
        String list = read("src/main/resources/templates/engineer/list.html");
        assertThat(list).contains("eng-careerSummary").contains("eng-selfPr")
                .contains("#{skillSheet.careerSummary}").contains("#{skillSheet.selfPr}");
        String js = read("src/main/resources/static/js/modules/engineer.js");
        assertThat(js).contains("careerSummary: $('#eng-careerSummary')")
                .contains("selfPr: $('#eng-selfPr')");
    }

    @Test
    void 経歴編集に工程と環境の入力がある() throws Exception {
        String detail = read("src/main/resources/templates/engineer/detail.html");
        assertThat(detail).contains("car-phase").contains("REQUIREMENT").contains("OPERATION")
                .contains("car-os").contains("car-db").contains("car-framework");
        String js = read("src/main/resources/static/js/modules/engineer-detail.js");
        assertThat(js).contains("phases: $('.car-phase:checked')")
                .contains("os: $('#car-os')").contains("framework: $('#car-framework')")
                // スキルカテゴリの表示（共有マスタの分類。表示のみ）
                .contains("skill-category-select");
    }

    @Test
    void 要員詳細のカテゴリは表示のみで共有マスタを書き換えない() throws Exception {
        String js = read("src/main/resources/static/js/modules/engineer-detail.js");
        // カテゴリは disabled 表示専用で、理由（スキルタグ管理側で変更）を title に出す
        assertThat(js).contains("skill-category-select\" disabled")
                .contains("categorySelect.attr('title', SES.i18n.t('skill.title'))")
                // 保存時にマスタ更新（PUT /api/skill-tags/{id}）を挟まない。
                // 一覧取得の GET /api/skill-tags は残るが、個別更新の経路は無い。
                .doesNotContain("/api/skill-tags/")
                .doesNotContain("find('.skill-category-select')");
    }

    @Test
    void 出力モーダルに年齢性別最寄駅の選択があり既定で外れている() throws Exception {
        for (String template : new String[]{
                "src/main/resources/templates/engineer/detail.html",
                "src/main/resources/templates/proposal/kanban.html"}) {
            String html = read(template);
            assertThat(html).contains("skillsheet-includeAge")
                    .contains("skillsheet-includeGender")
                    .contains("skillsheet-includeNearestStation")
                    .doesNotContain("id=\"skillsheet-includeAge\" checked");
        }
        assertThat(read("src/main/resources/static/js/modules/ai-skillsheet.js"))
                .contains("includeAge=").contains("includeNearestStation=");
        assertThat(read("src/main/resources/static/js/modules/proposal-kanban.js"))
                .contains("includeAge:").contains("includeNearestStation:");
        assertThat(read("src/main/resources/static/js/modules/resume-ingestion.js"))
                .contains("career-phases").contains("phases: $(this).find('.career-phases')");
    }

    @Test
    void 新規i18nキーが4言語に揃っている() throws Exception {
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String text = read("src/main/resources/" + bundle);
            for (String key : new String[]{"skillSheet.careerSummary", "skillSheet.selfPr",
                    "skillSheet.phase", "skillSheet.phase.requirement", "skillSheet.phase.operation",
                    "skillSheet.environment.os", "skillSheet.environment.db",
                    "skillSheet.environment.framework", "skillSheet.category",
                    "skillSheet.includeAge", "skillSheet.includeGender",
                    "skillSheet.includeNearestStation"}) {
                assertThat(text).as(bundle + " " + key).contains("\n" + key + "=");
            }
        }
    }
}
