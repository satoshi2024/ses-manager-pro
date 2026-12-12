package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #204: 顧客削除は楽観ロックの version を送る（一覧行から引き継ぐ）。 */
class Issue204CustomerDeleteUiContractTest {
    @Test
    void deleteCustomerSendsVersion() throws Exception {
        String js = new ClassPathResource("static/js/modules/customer.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("deleteCustomer(${cust.id}, ${cust.version")
                .contains("function deleteCustomer(id, version)")
                .contains("data: { version: version != null ? version : 1 }");
    }
}
