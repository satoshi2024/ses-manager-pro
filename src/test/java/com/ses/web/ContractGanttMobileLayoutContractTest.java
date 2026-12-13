package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** 契約ガントのモバイルレイアウト契約（#448）。 */
class ContractGanttMobileLayoutContractTest {

    @Test
    void スマホ幅で左列が縮み期間行が折り返す() throws Exception {
        String css = Files.readString(Path.of("src/main/resources/static/css/gantt.css"),
                StandardCharsets.UTF_8);
        String html = Files.readString(Path.of("src/main/resources/templates/contract/gantt.html"),
                StandardCharsets.UTF_8);
        assertThat(css).contains("@media (max-width: 576px)", "flex: 0 0 120px");
        assertThat(html).contains("flex-wrap gap-1 me-2", "max-width: 150px");
    }
}
