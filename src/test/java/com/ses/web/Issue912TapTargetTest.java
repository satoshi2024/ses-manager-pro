package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #912: スマホ幅（M1 390）で押せる所が24px未満の操作の守衛。
 *
 * <p>対象は提案かんばんのカード下アイコン（16×23）・要員詳細の各種ボタン
 * （32×23 / 16×23）と営業履歴スイッチ（29×14）・契約詳細のコンプライアンス
 * 操作（30×21）とチェック（14×14）・更新カレンダーの契約ピル（87×20）・
 * 各一覧のチェック（13×13）・ToDoの期限切れチェック（14×14）。
 *
 * <p>アイコンだけのボタンは {@code .tap-target-32} で全幅32×32px以上にし、
 * 共通の {@code .btn-sm} / {@code .form-check-input} / スイッチは
 * スマホ幅（768px以下）だけ共通CSSで広げる。PC幅の表の密度は変えない。
 * チェック／ラジオ自体は24×24pxとし、ラベルの上下余白と合わせて
 * 押せる高さを32px以上にする（入力自体を32pxにすると見た目が崩れるため）。
 */
@DisplayName("#912 押せる所が小さい操作のタップ領域")
class Issue912TapTargetTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    /** 指定セレクタのルール本文（最初の一致）を取り出す。 */
    private static String ruleBody(String css, String selectorRegex) {
        Matcher matcher = Pattern.compile(selectorRegex + "\\s*\\{([^}]*)\\}").matcher(css);
        assertThat(matcher.find()).as(selectorRegex).isTrue();
        return matcher.group(1);
    }

    private static long occurrences(String text, String token) {
        return text.split(Pattern.quote(token), -1).length - 1;
    }

    @Test
    @DisplayName("tap-target-32 は32×32px以上でアイコンを中央に置く")
    void tapTarget32Utility() throws IOException {
        String css = read("static/css/common.css");
        String body = ruleBody(css, "\\.tap-target-32");

        assertThat(body).contains("min-width: 32px", "min-height: 32px",
                "display: inline-flex", "align-items: center", "justify-content: center");
    }

    @Test
    @DisplayName("かんばん・要員詳細・契約詳細の小さいボタンに tap-target-32 が付いている")
    void smallIconButtonsUseTapTarget32() throws IOException {
        // 提案かんばん: メール送信・スキルシート出力・見積作成の3つ
        assertThat(occurrences(read("static/js/modules/proposal-kanban.js"), "tap-target-32"))
                .isEqualTo(3);
        // 要員詳細: 顔写真・スキル編集・担当追加・フォロー登録・ライフサイクル一覧・所属BP変更（#984）と、
        // 派遣の雇用条件（#1021）・雇入れ時の待遇明示書・待遇の説明の記録（#1026）の9つ
        assertThat(occurrences(read("templates/engineer/detail.html"), "tap-target-32"))
                .isEqualTo(9);
        // 要員詳細: 担当営業の⋯メニュー
        assertThat(occurrences(read("static/js/modules/engineer-detail.js"), "tap-target-32"))
                .isEqualTo(1);
        // 契約詳細: 確認済にする・対応開始・解消・例外承認の4つ
        assertThat(occurrences(read("static/js/modules/contract-compliance.js"), "tap-target-32"))
                .isEqualTo(4);
    }

    @Test
    @DisplayName("スマホ幅では btn-sm・チェック・スイッチが共通CSSで広がる")
    void mobileCommonControlsAreEnlarged() throws IOException {
        String css = read("static/css/common.css");
        int mediaStart = css.indexOf("/* 押せる所が小さい操作の共通補正（#912）");
        assertThat(mediaStart).isNotNegative();
        String block = css.substring(mediaStart, css.indexOf("/* ヘッダー右上", mediaStart));

        // PC幅の密度を変えないよう 768px 以下だけに効かせる
        assertThat(block).contains("@media (max-width: 768px)");
        // .btn-sm と btn-group-sm の高さ32px以上、py-0 / p-0 は幅も32px以上
        assertThat(block).contains(".content-area .btn-sm", ".content-area .btn-group-sm > .btn",
                "min-height: 32px", ".content-area .btn-sm.py-0", ".content-area .btn-sm.p-0",
                "min-width: 32px");
        // チェック／ラジオは24×24px（form-check-input でない表内の素のチェックも含む）
        assertThat(block).contains(".content-area .form-check-input",
                ".content-area .table input[type=\"checkbox\"]:not(.form-check-input)",
                ".content-area .table input[type=\"radio\"]:not(.form-check-input)",
                "width: 1.5rem", "height: 1.5rem");
        // ラベルの上下余白と合わせて押せる高さ32px以上にする
        assertThat(block).contains(".content-area .form-check", "min-height: 32px",
                ".content-area .form-check-label",
                "padding-top: 0.25rem", "padding-bottom: 0.25rem");
        // スイッチは44px幅（高さは form-check-input の24px）
        assertThat(block).contains(".content-area .form-switch .form-check-input",
                "width: 2.75rem");
    }

    @Test
    @DisplayName("更新カレンダーの契約ピルは高さ32px以上")
    void renewalPillIsAtLeast32pxHigh() throws IOException {
        String html = read("templates/contract/renewal-calendar.html");
        String body = ruleBody(html, "\\.renewal-pill");

        assertThat(body).contains("min-height: 32px");
    }

    @Test
    @DisplayName("対象のチェック・スイッチが実在する（CSSが空振りしない）")
    void targetControlsExist() throws IOException {
        // 要員詳細の営業履歴スイッチ
        assertThat(read("templates/engineer/detail.html"))
                .contains("form-check form-switch", "id=\"toggle-sales-history\"");
        // 契約詳細のチェック（法定業務ほか）
        assertThat(read("templates/contract/detail.html"))
                .contains("id=\"cpp-statutoryJobFlag\"", "class=\"form-check-input\"");
        // 請求書の一括選択と行のチェック（form-check-input でない素のチェック）
        assertThat(read("templates/invoice/list.html")).contains("id=\"selectAllInvoices\"");
        assertThat(read("static/js/modules/invoice.js")).contains("class=\"invoice-select\"");
        // ファイル隔離の一括選択と行のチェック
        assertThat(read("templates/file-quarantine/list.html")).contains("id=\"selectPage\"");
        assertThat(read("static/js/modules/file-quarantine.js")).contains("quarantine-check");
        // 発行者プロフィールの行のラジオ
        assertThat(read("static/js/modules/issuer-profile.js"))
                .contains("type=\"radio\" class=\"form-check-input\"");
        // ToDoの期限切れだけのチェック
        assertThat(read("templates/todo/list.html")).contains("id=\"taskOverdueFilter\"");
    }
}
