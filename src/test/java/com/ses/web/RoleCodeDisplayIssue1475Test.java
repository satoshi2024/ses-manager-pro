package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1475: currentRoleName は表示用に画面言語へ翻訳されるため、出し分け判定に使うと
 * 英・中・韓画面で管理者の生年月日・性別欄が消え、要員のToDo制限も外れる。
 * 判定は未翻訳の currentRoleCode で行い、表示だけ currentRoleName を使うこと。
 */
class RoleCodeDisplayIssue1475Test {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources", relative),
                StandardCharsets.UTF_8);
    }

    @Test
    void 要員画面の生年月日と性別は未翻訳ロールで出し分ける() throws Exception {
        String html = read("templates/engineer/list.html");
        assertThat(html).contains(
                "th:if=\"${currentRoleCode == '管理者' or currentRoleCode == 'HR'}\"");
        assertThat(html).doesNotContain("currentRoleName ==");
    }

    @Test
    void todo画面の要員判定は未翻訳ロールで出し分ける() throws Exception {
        String html = read("templates/todo/list.html");
        assertThat(html).contains("th:data-current-role=\"${currentRoleCode}\"");
        assertThat(html).contains("th:if=\"${currentRoleCode != '要員'}\"");
        assertThat(html).doesNotContain("currentRoleName");
    }

    @Test
    void 全テンプレートで翻訳済みロール名を判定に使わない() throws Exception {
        try (var paths = Files.walk(Path.of("src/main/resources/templates"))) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".html")).toList()) {
                String html = Files.readString(path, StandardCharsets.UTF_8);
                assertThat(html).as(path.toString())
                        .doesNotContain("currentRoleName ==", "currentRoleName !=");
            }
        }
    }
}
