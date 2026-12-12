package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #284: Excel出力でも担当営業「未設定」を salesUnassigned に変換して送る。 */
class Issue284ContractExportUiContractTest {
    @Test
    void exportConvertsNoneToSalesUnassigned() throws Exception {
        String js = new ClassPathResource("static/js/modules/contract.js").getContentAsString(StandardCharsets.UTF_8);
        int exportStart = js.indexOf("async function exportContracts()");
        assertThat(exportStart).isGreaterThanOrEqualTo(0);
        String exportFn = js.substring(exportStart, js.indexOf("function deleteContract", exportStart));
        assertThat(exportFn).contains("salesUnassigned: salesVal === 'none' ? true : null")
                .contains("salesUserId: salesVal === 'none' ? null : salesVal");
    }
}
