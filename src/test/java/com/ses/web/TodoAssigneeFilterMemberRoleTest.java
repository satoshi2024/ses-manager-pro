package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1316: 要員は autocomplete.view を持たないため、ToDo画面を開くたびに
 * 担当者候補（/api/autocomplete/assignable-users）の取得が403になっていた。
 * 要員は自分宛タスクのみを見るので、担当者絞り込みを出さず候補も取得しない。
 * 権限を広げて候補を返す方向にはしない（autocomplete.view は要員・顧客・
 * 案件・候補者等の候補全般に及ぶため）。
 */
class TodoAssigneeFilterMemberRoleTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources", relative),
                StandardCharsets.UTF_8);
    }

    @Test
    void 要員には担当者絞り込み欄を出さない() throws Exception {
        String html = read("templates/todo/list.html");
        int filterIndex = html.indexOf("id=\"taskAssigneeFilter\"");
        assertThat(filterIndex).isPositive();
        // 絞り込み欄を含む直前の div が要員以外に限定されていること
        String before = html.substring(Math.max(0, filterIndex - 400), filterIndex);
        // #1475: 表示用に翻訳される currentRoleName でなく未翻訳の currentRoleCode で比べる
        assertThat(before).contains("th:if=\"${currentRoleCode != '要員'}\"");
    }

    @Test
    void 要員では担当者候補を取得しない() throws Exception {
        String js = read("static/js/modules/todo.js");
        assertThat(js).contains("function isTodoMemberRole()");
        // 絞り込み候補・モーダル担当者候補の両経路で、取得前に要員判定で戻ること
        assertThat(js).contains(
                "function loadAssigneeFilterOptions() {\n    if (isTodoMemberRole()) return;");
        assertThat(js).contains("if (isTodoMemberRole()) return Promise.resolve();");
        // 要員以外では従来どおり候補を取得する（機能を落としていない）
        assertThat(js).contains("/api/autocomplete/assignable-users");
    }

    /** #1316再試験: 判定は表示言語で変わらない生ロールで行う（英・中・韓でも要員判定が外れない）。 */
    @Test
    void ロール判定は翻訳されない生ロールを使う() throws Exception {
        String html = read("templates/todo/list.html");
        assertThat(html).contains("th:data-current-role=\"${currentRoleCode}\"");
        assertThat(html).doesNotContain("currentRoleName");
        String engineer = read("templates/engineer/list.html");
        assertThat(engineer).contains("currentRoleCode == '管理者' or currentRoleCode == 'HR'");
        assertThat(engineer).doesNotContain("currentRoleName ==");
    }
}
