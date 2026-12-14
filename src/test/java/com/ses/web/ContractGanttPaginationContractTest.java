package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** 契約ガントのページング取得契約（#446）。 */
class ContractGanttPaginationContractTest {

    @Test
    void 上限100件ページを辿って最大1000件まで取得し超過時は警告する() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/contract-gantt.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("const PAGE_SIZE = 100;", "const MAX_TOTAL = 1000;",
                "fetchGanttPage(current + 1, list, total)",
                "js.gantt.maxLimitReachedDetail")
                .doesNotContain("size=1000");
    }
}
