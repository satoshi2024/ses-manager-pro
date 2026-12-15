package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BP要員空き取込レビューで原本テキストの種別に内部値「PASTE」が
 * そのまま表示される問題（#299）の回帰テスト。
 * 種別は利用者向け文言（テキスト貼付 / emlファイル）へ変換して表示し、
 * テンプレート初期値にも内部値を出さないことを固定する。
 */
class BpIngestionSourceLabelIssue299Test {

    @Test
    void 原本種別は利用者向け文言で表示される() throws IOException {
        String js = Files.readString(Paths.get(
                "src/main/resources/static/js/modules/bp-availability-ingestion.js"));
        assertTrue(js.contains("sourceTypeLabel(job.fileExt)"), "種別ラベル変換を通していない");
        // #560 で表示文言はメッセージキー（4言語）にした。既定文言も残す。
        assertTrue(js.contains("t('mailIngestion.paste', 'テキスト貼付')"), "PASTE の表示文言が無い");
        assertTrue(js.contains("'bpAvailabilityIngestion.source.file'"), "ファイル種別の表示文言が無い");
        assertFalse(js.contains("$('#rv-sourceType').text(job.fileExt"),
                "内部値をそのまま表示している");

        String html = Files.readString(Paths.get(
                "src/main/resources/templates/bp-availability-ingestion/review.html"));
        assertFalse(html.contains("id=\"rv-sourceType\">PASTE<"),
                "テンプレート初期値に内部値 PASTE が残っている");
    }
}
