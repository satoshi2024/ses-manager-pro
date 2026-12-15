package com.ses.service.impl;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #651 配備前に保存された配信履歴の明文tokenを伏せる V216 の契約。
 * 実MySQLは mysql gate でしか動かないため、ここでは SQL の対象・伏せ字形式と、
 * SQL 内の正規表現が送信時の {@link MailServiceImpl#redactTokenParameters} と
 * 同じ結果になることを固定する（POSIX の空白クラスだけ Java 表記へ読み替える）。
 */
class MailDeliveryTokenRedactionMigrationTest {

    private static final Path MIGRATION =
            Path.of("src/main/resources/db/migration/V216__redact_mail_delivery_token.sql");

    @Test
    void 配信履歴の本文だけを送信時と同じ伏せ字で更新する() throws Exception {
        String sql = Files.readString(MIGRATION, StandardCharsets.UTF_8);
        String statements = sql.replaceAll("(?m)^--.*$", "");
        assertThat(statements).contains("UPDATE t_mail_delivery")
                .contains("REGEXP_REPLACE(body,")
                .contains("'$1***', 1, 0, 'i')")
                .contains("WHERE REGEXP_LIKE(body,");
        // 招待そのものを失効させない（tokenのhash側・招待表には触らない）。削除もしない。
        assertThat(statements.toUpperCase(java.util.Locale.ROOT))
                .doesNotContain("DELETE").doesNotContain("DROP").doesNotContain("PORTAL");
    }

    @Test
    void sqlの正規表現は送信時の伏せ字化と一致する() throws Exception {
        String sql = Files.readString(MIGRATION, StandardCharsets.UTF_8);
        Matcher quoted = Pattern.compile("'([^']*\\?:token[^']*)'").matcher(sql);
        assertThat(quoted.find()).as("migration内のtoken正規表現").isTrue();
        String mysqlPattern = quoted.group(1);
        // UPDATE と WHERE で同じpatternを使う（片方だけ直して取りこぼさない）。
        assertThat(sql.split(Pattern.quote("'" + mysqlPattern + "'"), -1)).hasSize(3);
        Pattern java = Pattern.compile(mysqlPattern.replace("[:space:]", "\\s"),
                Pattern.CASE_INSENSITIVE);

        List<String> bodies = List.of(
                "招待: https://example.invalid/portal/accept?token=abc123XYZ-_ です",
                "https://example.invalid/a?x=1&access_token=SECRET1&y=2 と ?TOKEN=SECRET2#frag",
                "refresh_token はクエリでなければ残る。?refresh_token=SECRET3\n次の行",
                "?auth_token=SECRET4&id_token=SECRET5&token=***",
                "token=クエリ外の値は対象外。?tokens=SECRET6 も別名なので対象外",
                "本文だけのメール（リンクなし）");
        for (String body : bodies) {
            assertThat(java.matcher(body).replaceAll("$1***"))
                    .as(body).isEqualTo(MailServiceImpl.redactTokenParameters(body));
        }
        assertThat(java.matcher(bodies.get(1)).replaceAll("$1***"))
                .doesNotContain("SECRET1").doesNotContain("SECRET2")
                .contains("access_token=***&y=2").contains("TOKEN=***#frag");
    }
}
