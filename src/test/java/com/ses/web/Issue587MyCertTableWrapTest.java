package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #587: 資格履歴テーブルの見出し・状態・日付が単語途中で改行されない契約。 */
class Issue587MyCertTableWrapTest {

    @Test
    void headersDatesAndStateDoNotBreakMidWord() throws Exception {
        String html = Files.readString(Path.of(
                "src/main/resources/templates/my/certification-learning-skill-gap.html"));
        assertFalse(html.contains(".my-cert-table th, .my-cert-table td { white-space: normal; word-break: break-word; }"), html);
        assertTrue(html.contains(".my-cert-table { min-width: 640px; }"), html);
        assertTrue(html.contains(".my-cert-table th { white-space: nowrap; }"), html);
        assertTrue(html.contains(".my-cert-table td:nth-child(2)"), html);
        assertTrue(html.contains(".my-cert-table td:nth-child(4)"), html);
        // スマホ幅で証憑列を隠す既存契約は維持する。
        assertTrue(html.contains(".my-cert-table .optional-column { display: none; }"), html);
    }
}
