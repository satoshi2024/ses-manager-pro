package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #271: 要員詳細「担当営業」カードの最下行メニューが次の「フォロー履歴」カードに
 * 隠れる不具合の回帰テスト。
 *
 * <p>原因は .card の backdrop-filter が stacking context を作り、後続カードが
 * 前のカード内のドロップダウンより前面に描かれること。ドロップダウンが開いている
 * カード自体を position + z-index で前面に出すルールがあることを固定する
 * （描画そのものはブラウザ確認が必要なため、ここではCSS契約を検証する）。
 */
class Issue271SalesRepDropdownStackingTest {

    @Test
    void openDropdownCardIsRaisedAboveFollowingCards() throws Exception {
        String css = new ClassPathResource("static/css/common.css")
                .getContentAsString(StandardCharsets.UTF_8);

        // 前提: .card が backdrop-filter で stacking context を作る
        assertThat(css).contains("backdrop-filter: blur(10px)");

        Matcher m = Pattern.compile(
                "\\.card:has\\(\\.dropdown-menu\\.show\\)\\s*\\{([^}]*)\\}").matcher(css);
        assertThat(m.find()).as("開いたドロップダウンを持つカードを前面に出すルール").isTrue();
        String rule = m.group(1);
        assertThat(rule).contains("position: relative");

        Matcher z = Pattern.compile("z-index:\\s*(\\d+)").matcher(rule);
        assertThat(z.find()).as("z-index 指定").isTrue();
        int zIndex = Integer.parseInt(z.group(1));
        // 後続カード（auto）より前面、ヘッダー(1020)・モーダル(1055)より背面
        assertThat(zIndex).isBetween(1, 1019);
    }
}
