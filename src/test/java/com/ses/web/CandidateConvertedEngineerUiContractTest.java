package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #839: 候補者詳細に変換済みエンジニアIDと要員詳細への導線を表示する契約。 */
class CandidateConvertedEngineerUiContractTest {

    @Test
    void detailShowsConvertedEngineerIdWithLinkOnlyWhenConverted() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/candidate/detail.html"));
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/candidate.js"));
        assertTrue(html.contains("id=\"row-convertedEngineer\""));
        assertTrue(html.contains("#{candidate.convertedEngineerId}"));
        assertTrue(js.contains("c.convertedEngineerId"));
        assertTrue(js.contains("'/engineer/detail?id=' + encodeURIComponent(convertedEngineerId)"));
        assertTrue(js.contains("$('#row-convertedEngineer').addClass('d-none')"));
    }
}
